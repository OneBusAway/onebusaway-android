/*
 * Copyright (C) 2026 Open Transit Software Foundation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.onebusaway.android.tracking

import android.util.Log
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import org.onebusaway.android.api.net.ObaApiProvider
import org.onebusaway.android.preferences.PreferencesRepository
import org.onebusaway.android.time.WallTime

private const val TAG = "TrackedRouteStore"

/** Encodes and decodes the persisted tracked-trip list. Pure, so the JVM tests drive it directly. */
internal object TrackedRoutesJson {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(routes: List<TrackedRoute>): String = json.encodeToString(routes)

    /**
     * The stored list, or null when the payload cannot be read — a payload written by a newer format,
     * or truncated by a crash mid-write. A tracked row is a live, minutes-long intention, so there is
     * nothing there worth repairing; the store drops it and says so. Reporting it is the store's job,
     * not this object's, so this stays free of `android.util.Log` and testable on the JVM (the shape
     * `ReminderPlanJson` uses for the same reason).
     *
     * Deliberately narrow: [IllegalArgumentException] covers malformed JSON (`SerializationException`
     * extends it) and JSON that decodes but violates [TrackedRoute]'s own `require`s. Anything else is
     * not a bad payload and must not be silenced.
     *
     * A list that decodes cleanly but breaks the *list's* invariants — a key tracked twice, or more
     * rows than [MAX_TRACKED_ROUTES] — is unreadable for the same reason: `withTracked` is the only
     * thing that ever builds a tracked list, so a list it could not have produced did not come from
     * this app. [load] publishes what comes back here as-is, and repairing it would silently pick
     * which of the rider's rows to drop.
     */
    fun decode(value: String): List<TrackedRoute>? = try {
        json.decodeFromString<List<TrackedRoute>>(value).takeIf { it.holdsTrackedInvariants() }
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * The route rows the rider is currently tracking — the single source of truth for the feature.
 *
 * [TripTrackingService] renders it and never owns it, so which rows are tracked survives the service
 * being killed and restarted, and a "stop tracking" tap is a write here rather than a message to a
 * service that may not be running. Order is meaning, not history: first is the most-recently-tracked
 * session and therefore the one promoted to the prominent slot (see [withTracked]).
 *
 * Persisted through [PreferencesRepository] as one JSON slot rather than as a Room table: the list
 * is at most [MAX_TRACKED_ROUTES] rows long, is rewritten whole on every change, and has no queries —
 * a schema migration would buy nothing. Reads are synchronous (the repository keeps a cache in
 * front of DataStore), so the initial load costs no suspension.
 *
 * Tracked routes are scoped to the OBA deployment (region) they were created in. The store filters
 * the persisted list to only return routes for the current [ObaApiProvider.deploymentKey], so a
 * region switch does not leave stale rows polling the wrong server (#2488).
 */
@Singleton
class TrackedRouteStore internal constructor(
    private val preferences: PreferencesRepository,
    private val deployment: () -> String
) {

    @Inject
    constructor(
        preferences: PreferencesRepository,
        obaApiProvider: ObaApiProvider
    ) : this(preferences, { obaApiProvider.deploymentKey })

    @Volatile
    private var allRoutes: List<TrackedRoute> = load()

    private val _routes = MutableStateFlow(filterByCurrentDeployment(allRoutes))

    /** The tracked rows for the current deployment, most-recently-tracked first. */
    val routes: StateFlow<List<TrackedRoute>> = _routes.asStateFlow()

    /** The current deployment key, derived from [ObaApiProvider]. */
    val currentDeploymentKey: String
        get() = deployment()

    /** Filters the tracked list to only include routes for the current deployment. */
    private fun filterByCurrentDeployment(list: List<TrackedRoute>): List<TrackedRoute> {
        val current = currentDeploymentKey
        if (current.isBlank()) return emptyList()
        return list.filter { it.key.deploymentKey == current }
    }

    /**
     * The tracked row keys for the current deployment, live. Every surface that draws a route row
     * overlays this to decide whether the row's menu offers "track" or "stop tracking" — the same
     * reactive-overlay shape the starred-route set uses, so a Track from any surface re-flags every
     * open list with no re-fetch.
     */
    val trackedKeys: Flow<Set<TrackedRouteKey>> = routes.map { list -> list.mapTo(mutableSetOf()) { it.key } }

    /** True when [key]'s row is currently tracked in the current deployment. */
    fun isTracking(key: TrackedRouteKey): Boolean {
        val current = currentDeploymentKey
        return current.isNotBlank() && key.deploymentKey == current && allRoutes.any { it.key == key }
    }

    /**
     * Starts tracking [route] as of [now], or — when its row is already tracked — promotes that
     * session to the prominent slot and re-dates it. Never a silent no-op: a rider who taps Track on a
     * row they are already tracking is asking for it to be the one they see (onebusaway-ios #1243),
     * and asking again is asking for the full session again, not the tail of an old one.
     *
     * The stamp is applied here rather than trusted from [route] because callers build a
     * [TrackedRoute] to *describe* a row — a My Lists badge rebuilds one on every arrivals poll — and
     * only this call means "the rider started watching it".
     */
    fun track(route: TrackedRoute, now: WallTime) {
        update { it.withTracked(route.copy(startedAtMs = now.epochMs)) }
    }

    /**
     * Puts the tracked set back to exactly [routes] — the undo half of [track], for a caller whose own
     * work failed after the write.
     *
     * Not a general setter, and not interchangeable with [untrack]: a [track] call can *promote* a row
     * that was already tracked, so undoing it means restoring the list that was there, not removing the
     * row. Takes a list this store previously published, which is why it needs no invariant check.
     */
    fun restore(routes: List<TrackedRoute>) {
        update { existing ->
            val current = currentDeploymentKey
            val otherDeployments = if (current.isBlank()) {
                existing
            } else {
                existing.filterNot { it.key.deploymentKey == current }
            }
            (routes + otherDeployments).take(MAX_TRACKED_ROUTES)
        }
    }

    /** Stops tracking the session identified by [key] in the current deployment. */
    fun untrack(key: TrackedRouteKey) {
        update { it.withoutKey(key) }
    }

    /** Stops tracking every row in [keys] as one write — a batch retirement is one logical change,
     *  and per-key writes would each rewrite the stored list. */
    fun untrackAll(keys: Collection<TrackedRouteKey>) {
        update { list -> list.filterNot { it.key in keys } }
    }

    /** Stops tracking whichever session the notification with this row [id] belongs to. */
    fun untrackById(id: String) {
        allRoutes.firstOrNull { it.id == id }?.let { untrack(it.key) }
    }

    /** Stops tracking everything in the current deployment. */
    fun clear() {
        val current = currentDeploymentKey
        if (current.isBlank()) return
        update { list -> list.filterNot { it.key.deploymentKey == current } }
    }

    /** Re-projects [routes] against the current deployment after a region switch or demo-mode toggle. */
    fun refreshDeployment() {
        update { it }
    }

    /** Clears all tracked routes for deployments other than the current one. */
    fun clearStaleDeployments() {
        if (currentDeploymentKey.isBlank()) return
        update { list -> filterByCurrentDeployment(list) }
    }

    private fun load(): List<TrackedRoute> {
        val stored = preferences.getString(KEY, null) ?: return emptyList()
        return TrackedRoutesJson.decode(stored) ?: run {
            Log.w(TAG, "Discarding unreadable tracked-route state")
            emptyList()
        }
    }

    @Synchronized
    private fun update(op: (List<TrackedRoute>) -> List<TrackedRoute>) {
        val next = op(allRoutes)
        if (next != allRoutes) {
            allRoutes = next
            preferences.setString(KEY, if (next.isEmpty()) null else TrackedRoutesJson.encode(next))
        }
        val filtered = filterByCurrentDeployment(allRoutes)
        if (_routes.value != filtered) {
            _routes.value = filtered
        }
    }

    private companion object {
        const val KEY = "tracked_routes"
    }
}
