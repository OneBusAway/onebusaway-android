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
package org.onebusaway.android.ui.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.util.Log
import dagger.hilt.android.EntryPointAccessors
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.onebusaway.android.api.data.StopArrivals
import org.onebusaway.android.api.data.StopArrivalsDataSource
import org.onebusaway.android.api.data.arrivalsWidenedWhileEmpty
import org.onebusaway.android.app.di.WidgetEntryPoint
import org.onebusaway.android.models.ArrivalData
import org.onebusaway.android.models.Status
import org.onebusaway.android.models.resolveTimes
import org.onebusaway.android.time.ElapsedTime
import org.onebusaway.android.time.ServerTime
import org.onebusaway.android.ui.arrivals.DefaultArrivalsRepository
import org.onebusaway.android.util.GeoPoint

/**
 * Fetches arrival times for a widget's stop and saves the result to [WidgetPrefs] as a
 * [WidgetArrivalSnapshot], then has [StopTimesWidget.updateArrivalsFromCache] redraw the widget from it.
 *
 * A plain coroutine, held open by the broadcast that asked for it ([keepAliveWhileFetching]), and
 * deliberately not `WorkManager`: when its queue empties, WorkManager disables its own
 * `RescheduleReceiver`, which Android reports as a package change, and a launcher answers that by
 * rebuilding every one of the app's widgets. Fetching each minute, that was a blink each minute.
 *
 * So there is no retry or backoff here either. A fetch that fails leaves the widget on what it had,
 * and the next tick, a minute on, is the retry.
 */
internal object WidgetArrivalFetcher {

    private const val TAG = "WidgetArrivalFetcher"

    // Upper bound on waiting for the cold-start region load (a local read); the next tick tries again.
    private val REGION_LOAD_TIMEOUT = 5.seconds

    // How long a broadcast is held open for its fetches. Under the ten seconds a foreground broadcast
    // (APPWIDGET_UPDATE is one) gets before the system calls the app unresponsive.
    private val KEEP_ALIVE_LIMIT = 8.seconds

    // Guarded by this object's monitor.
    private val running = mutableMapOf<Int, Job>()

    /**
     * Starts a fetch for [widgetId].
     *
     * @param replaceRunning whether to start over when one is already under way. Yes for the refresh
     * button and a changed configuration, which the running fetch may predate; no for the widget's
     * own tick, which only wants one to happen.
     */
    @Synchronized
    fun fetch(context: Context, widgetId: Int, replaceRunning: Boolean = true) {
        val existing = running[widgetId]
        if (existing?.isActive == true) {
            if (!replaceRunning) return
            existing.cancel()
        }
        val appContext = context.applicationContext
        running[widgetId] = WidgetEntryPoint.get(appContext).appScope().launch { fetchAndDraw(appContext, widgetId) }
    }

    @Synchronized
    private fun activeFetches(): List<Job> {
        running.values.removeAll { !it.isActive }
        return running.values.toList()
    }

    /**
     * Keeps the process alive for the fetches under way, on behalf of the broadcast whose [pending]
     * result this is: without it the process may be frozen as soon as `onReceive` returns. Call with
     * `goAsync()`. Past [KEEP_ALIVE_LIMIT] the fetches are left to finish on their own if they can.
     */
    fun keepAliveWhileFetching(context: Context, pending: () -> BroadcastReceiver.PendingResult) {
        val fetches = activeFetches()
        if (fetches.isEmpty()) return
        val result = pending()
        WidgetEntryPoint.get(context).appScope().launch {
            try {
                withTimeoutOrNull(KEEP_ALIVE_LIMIT) { fetches.joinAll() }
            } finally {
                result.finish()
            }
        }
    }

    private suspend fun fetchAndDraw(context: Context, widgetId: Int) {
        val config = WidgetPrefs.loadConfig(context, widgetId)
        if (config == null || config.routeShortNames.isEmpty()) {
            // Widget was deleted, not configured yet, or has no routes selected.
            Log.d(TAG, "id=$widgetId no usable config, skipping")
            return
        }

        val entryPoint = WidgetEntryPoint.get(context)
        val deployments = entryPoint.widgetDeployments()

        // Also on failure, to take the refresh button's spinner down.
        fun redraw() = StopTimesWidget.updateArrivalsFromCache(context, widgetId)

        // Requests go to the app's current server, so only fetch when that's this widget's (see WidgetDeployment).
        if (!config.isServedBy(deployments.awaitCurrent(REGION_LOAD_TIMEOUT))) {
            Log.d(TAG, "id=$widgetId app is on another server or still loading its region, not fetching")
            redraw()
            return
        }

        val receivedBefore = entryPoint.elapsedClock().now()
        val window = WidgetPrefs.loadSnapshot(context, widgetId, config)?.let { last ->
            last.sinceFetch(receivedBefore)?.let { last.nextFetchWindow(ServerTime(last.serverTimeAtFetchMs) + it, DefaultArrivalsRepository.MINUTES_AFTER_DEFAULT) }
        } ?: DefaultArrivalsRepository.MINUTES_AFTER_DEFAULT
        val response = fetchArrivals(entryPoint.stopArrivalsDataSource(), config.stopId, window).getOrNull()
        // Replaced by a newer fetch while this one was out: that one draws.
        currentCoroutineContext().ensureActive()
        if (response == null) {
            Log.w(TAG, "id=$widgetId fetch failed")
            redraw()
            return
        }

        val built = buildWidgetSnapshot(config.stopId, config.routeShortNames, response, entryPoint.elapsedClock().now())
        // Reconfigured mid-fetch: don't overwrite what the replacement fetch saves.
        val current = WidgetPrefs.loadConfig(context, widgetId)
        if (current == null || !built.isFor(current)) {
            Log.d(TAG, "id=$widgetId config changed during fetch, discarding result")
            return
        }
        // Server switched mid-fetch: the answer may be from the wrong one.
        if (!config.isServedBy(deployments.current())) {
            Log.d(TAG, "id=$widgetId server changed during fetch, discarding result")
            redraw()
            return
        }
        WidgetPrefs.saveSnapshot(context, widgetId, built)
        Log.d(TAG, "id=$widgetId fetch succeeded, updating widget")
        redraw()
    }

    /**
     * Fetches arrivals for [stopId] with the arrivals board's own widen-on-empty policy, starting at
     * [minutesAfter] (see [WidgetArrivalSnapshot.nextFetchWindow]). A failure comes back as it is, so the
     * caller can tell "network failure" from "no upcoming service" (an empty but successful result).
     */
    private suspend fun fetchArrivals(dataSource: StopArrivalsDataSource, stopId: String, minutesAfter: Int): Result<StopArrivals> = dataSource.arrivalsWidenedWhileEmpty(
        stopId,
        minutesAfter,
        DefaultArrivalsRepository.MINUTES_AFTER_INCREMENT,
        DefaultArrivalsRepository.MINUTES_AFTER_MAX
    )
}

/**
 * Converts a fetch into a [WidgetArrivalSnapshot]. Every configured route is included, empty ones
 * with no arrivals. Departed arrivals are dropped before caching and all upcoming ones kept, so trips that depart
 * before the next fetch don't leave the row empty.
 */
internal fun buildWidgetSnapshot(
    stopId: String,
    routeShortNames: Map<String, String>,
    arrivals: List<ArrivalData>,
    serverNow: ServerTime,
    receivedAt: ElapsedTime,
    routeColor: (routeId: String) -> Int? = { null },
    stopPoint: GeoPoint? = null,
    stopDirection: String? = null,
    searchedMinutes: Int? = null
): WidgetArrivalSnapshot {
    val arrivalsByRoute = arrivals
        .filter { it.routeId in routeShortNames }
        .groupBy({ it.routeId }, { it.toSnapshotArrival() })
        .mapValues { (_, routeArrivals) -> routeArrivals.filter { it.isShownAt(serverNow) }.sortedBy { it.displayTimeMs } }

    val (routesWithArrivals, routesWithoutArrivals) = routeShortNames
        .map { (routeId, shortName) -> WidgetArrivalSnapshot.Route(shortName, arrivalsByRoute[routeId].orEmpty(), routeColor(routeId), routeId) }
        .partition { it.arrivals.isNotEmpty() }

    return WidgetArrivalSnapshot(
        stopId = stopId,
        routeIds = routeShortNames.keys,
        serverTimeAtFetchMs = serverNow.epochMs,
        receivedAtElapsedMs = receivedAt.ms,
        // Routes with arrivals sorted soonest-first; routes with no arrivals appended after.
        routes = routesWithArrivals.sortedBy { it.arrivals.first().displayTimeMs } + routesWithoutArrivals,
        stopLat = stopPoint?.latitude,
        stopLon = stopPoint?.longitude,
        stopDirection = stopDirection,
        searchedMinutes = searchedMinutes
    )
}

/**
 * [response] as the widget caches it for [stopId]'s [routeShortNames], received at [receivedAt]: the
 * one mapping from a fetch to a snapshot, shared by the widget and its setup preview.
 */
internal fun buildWidgetSnapshot(stopId: String, routeShortNames: Map<String, String>, response: StopArrivals, receivedAt: ElapsedTime) = buildWidgetSnapshot(
    stopId = stopId,
    routeShortNames = routeShortNames,
    arrivals = response.arrivals,
    serverNow = ServerTime(response.currentTime),
    receivedAt = receivedAt,
    routeColor = { response.route(it)?.color },
    stopPoint = response.stop?.let { GeoPoint(it.latitude, it.longitude) },
    stopDirection = response.stop?.direction,
    searchedMinutes = response.minutesAfter
)

/** The trip's shown instants come from [resolveTimes], the same rule the arrivals board uses. */
private fun ArrivalData.toSnapshotArrival(): WidgetArrivalSnapshot.Arrival {
    val times = resolveTimes()
    return WidgetArrivalSnapshot.Arrival(
        scheduledTimeMs = times.scheduled.epochMs,
        displayTimeMs = times.display.epochMs,
        isPredicted = times.hasPrediction,
        isCanceled = status == Status.CANCELED,
        // A partial response leaves tripId blank; then there is no trip to open.
        tripId = tripId.ifBlank { null },
        directionId = directionId,
        headsign = headsign?.ifBlank { null }
    )
}
