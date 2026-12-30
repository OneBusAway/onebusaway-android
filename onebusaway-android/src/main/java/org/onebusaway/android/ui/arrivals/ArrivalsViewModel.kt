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
package org.onebusaway.android.ui.arrivals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlin.time.Duration
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.onebusaway.android.api.net.ObaRateLimit
import org.onebusaway.android.time.WallTime
import org.onebusaway.android.tracking.TrackedRouteKey
import org.onebusaway.android.tracking.TrackedRouteStore

/**
 * ViewModel for the arrivals screen. The 60-second polling loop lives in the screen (driven by the
 * host lifecycle); this exposes [refresh] for it to call plus the user actions. The current time
 * window ([minutesAfter]) grows with "load more".
 *
 * Assisted-injected: [repository] comes from Dagger, while [stopId] is a runtime arg supplied by each
 * host via [Factory] — the NavHost destination passes the nav-arg stop id, the home sheet passes the
 * focused stop's (dynamic) id, and the report picker passes its stop. Plain `@AssistedInject` (not
 * `@HiltViewModel`) so the [Factory] can be `@Inject`ed into each host and used inside
 * `viewModelFactory {}` — Hilt forbids injecting a `@HiltViewModel`'s assisted factory, and the home
 * sheet's per-stop cleared `ViewModelStoreOwner` isn't Hilt-aware, so `hiltViewModel()` can't serve it
 * either.
 */
class ArrivalsViewModel @AssistedInject constructor(
    @Assisted private val stopId: String,
    private val repository: ArrivalsRepository,
    private val trackedRoutes: TrackedRouteStore,
    private val rateLimit: ObaRateLimit
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(stopId: String): ArrivalsViewModel
    }

    // --- Reactive state sources. The UI [state] is derived from these, so a user action updates the
    // screen by mutating a source rather than imperatively recomputing and assigning the state. -----

    /** The latest fetched snapshot (null until the first load). */
    private val loaded = MutableStateFlow<ArrivalsData?>(null)

    /** Set only when a load fails with nothing to show; cleared by any successful load. */
    private val fatalError = MutableStateFlow<String?>(null)

    /**
     * The UI state: the fetched [loaded] snapshot projected through the repository's hide/show
     * decisions. Those decisions are the store itself, observed as a flow — there is no in-memory
     * hidden mirror to keep in sync, so a hide/un-hide from *any* surface (the swipe gesture, the
     * alert dialog and its Undo, "show hidden alerts") is reflected here with nothing to reconcile.
     * See #1593.
     */
    val state: StateFlow<ArrivalsUiState> =
        combine(
            loaded,
            repository.alertHideState(),
            // Combined only to stay within combine's five typed sources; all three are per-stop
            // board-filter overlays.
            combine(
                repository.favoriteRouteIds(),
                repository.hiddenRouteIds(stopId),
                repository.arrivalDepartureFilter(stopId)
            ) { favoriteRouteIds, hiddenRouteIds, filter -> Triple(favoriteRouteIds, hiddenRouteIds, filter) },
            trackedRoutes.trackedKeys,
            fatalError
        ) { data, hideState, (favoriteRouteIds, hiddenRouteIds, arrivalDepartureFilter), trackedRows, error ->
            when {
                data != null -> data.toContent(hideState, favoriteRouteIds, hiddenRouteIds, arrivalDepartureFilter, trackedRows)
                error != null -> ArrivalsUiState.Error(error)
                else -> ArrivalsUiState.Loading
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, ArrivalsUiState.Loading)

    /**
     * Emits the map-relevant snapshot after each successful load. The map panel uses this to recenter
     * the map, move the FABs, and fire arrival-info tutorials without the ViewModel itself touching
     * Android. Empty for the standalone screen, which ignores it.
     */
    private val _arrivalsLoaded = MutableSharedFlow<ArrivalsLoaded>(extraBufferCapacity = 1)
    val arrivalsLoaded: SharedFlow<ArrivalsLoaded> = _arrivalsLoaded.asSharedFlow()

    private var minutesAfter = DefaultArrivalsRepository.MINUTES_AFTER_DEFAULT

    /** Wall-clock time of the last completed load, read by the screen's polling loop. */
    var lastResponseTime: WallTime = WallTime(0L)
        private set

    /**
     * How soon after [lastResponseTime] to poll again when that refresh met a rate limit, instead of
     * the full period: until the server may be asked again (#2410), so a stop opened during a 429
     * cooldown isn't left on an error or stale arrivals for a minute. Only after the first refresh in a
     * row that wasn't fresh: one early retry per streak, so a limit that persists doesn't speed the
     * board up. Null otherwise.
     */
    var earlyRetryAfter: Duration? = null
        private set

    /** Whether the refresh before the latest one landed fresh data, for [earlyRetryAfter]. */
    private var lastRefreshFresh = true

    /**
     * Bumped at the start of every [refresh]; a refresh applies its result only while it's still the
     * latest. The poll loop awaits its own `refresh()` sequentially, but [manualRefresh]/[loadMore]
     * each launch one, so a user refresh can run concurrently with an in-flight poll and finish out of
     * order — without this guard the older-started one's `loaded.value = data` would clobber the fresher
     * result (a spurious stale flag / older arrivals). Confined to the ViewModel dispatcher (the only
     * suspension in [refresh] is the fetch), so a plain `Int` needs no synchronization. See #1933.
     */
    private var refreshGeneration = 0

    /**
     * Loads the arrivals once. Suspends until done so the screen's polling loop can measure the
     * 60s interval from completion. A failed refresh keeps any existing content (the repository
     * already returns the last good data as stale); it only surfaces [ArrivalsUiState.Error]
     * when there is nothing to show.
     *
     * Returns true when a *fresh* network response landed and was applied — a stale fallback (the
     * repository returns the last good data flagged `isStale` on failure-with-content), a hard failure,
     * or a completion superseded by a newer refresh (#1933) returns false. Consumed by [loadMore], and
     * sets [earlyRetryAfter].
     */
    suspend fun refresh(): Boolean {
        val generation = ++refreshGeneration
        val result = repository.getArrivals(stopId, minutesAfter)
        // A newer refresh started while this one was in flight — drop this (now stale) completion so it
        // can't overwrite the fresher state, emit an out-of-date map snapshot, or push the poll timer
        // (measured against the *shown* data) past the fresher completion. See #1933.
        if (generation != refreshGeneration) return false
        lastResponseTime = WallTime.now()
        val fresh = result.fold(
            onSuccess = { data ->
                minutesAfter = data.minutesAfter
                fatalError.value = null
                loaded.value = data
                repository.lastLoaded()?.let { _arrivalsLoaded.tryEmit(it) }
                !data.isStale
            },
            onFailure = { error ->
                if (loaded.value == null) fatalError.value = error.message.orEmpty()
                false
            }
        )
        earlyRetryAfter = if (!fresh && lastRefreshFresh) rateLimit.rateLimitedFor() else null
        lastRefreshFresh = fresh
        return fresh
    }

    /** Refreshes from a user action (the toolbar refresh button or Retry). */
    fun manualRefresh() {
        viewModelScope.launch { refresh() }
    }

    private val _loadingMore = MutableStateFlow(false)

    /** Whether a "load more trips" request is in flight, for the list footer button's spinner. */
    val loadingMore: StateFlow<Boolean> = _loadingMore.asStateFlow()

    /** Widens the time window and reloads (the arrivals list's "load more trips" footer button). */
    fun loadMore() {
        if (_loadingMore.value) return
        minutesAfter += DefaultArrivalsRepository.MINUTES_AFTER_INCREMENT
        _loadingMore.value = true
        viewModelScope.launch {
            try {
                refresh()
            } finally {
                _loadingMore.value = false
            }
        }
    }

    /**
     * Toggles the route star wholesale (#1751): stars the route if it isn't already (else unstars) and
     * backfills the route details. No reload — the star + drawer promotion re-flag reactively from the
     * repository's [ArrivalsRepository.favoriteRouteIds] overlay.
     */
    fun toggleRouteFavorite(actions: ArrivalActions) {
        val starred = (state.value as? ArrivalsUiState.Content)
            ?.favoriteRouteIds?.contains(actions.routeId) == true
        viewModelScope.launch {
            repository.favoriteRoute(
                routeId = actions.routeId,
                shortName = actions.routeShortName,
                longName = actions.routeLongName,
                favorite = !starred
            )
        }
    }

    /** "Show only this route" (#2366): hides every other route the stop serves. */
    fun showOnlyRoute(routeId: String) {
        val content = state.value as? ArrivalsUiState.Content ?: return
        setHiddenRoutes(content.stopRouteIds - routeId)
    }

    /** "Hide this route" (#2366): adds [routeId] to the routes hidden at this stop. */
    fun hideRoute(routeId: String) {
        val content = state.value as? ArrivalsUiState.Content ?: return
        setHiddenRoutes(content.hiddenRouteIds + routeId)
    }

    /** Undoes a [hideRoute] (#2366): takes [routeId] back out of the routes hidden at this stop. */
    fun unhideRoute(routeId: String) {
        val content = state.value as? ArrivalsUiState.Content ?: return
        setHiddenRoutes(content.hiddenRouteIds - routeId)
    }

    /** "Show all routes" (#2366): clears this stop's route filter. */
    fun showAllRoutes() = setHiddenRoutes(emptySet())

    /** No reload — the board re-filters reactively from [ArrivalsRepository.hiddenRouteIds]. */
    private fun setHiddenRoutes(routeIds: Set<String>) {
        viewModelScope.launch { repository.setHiddenRoutes(stopId, routeIds) }
    }

    /** Sets the stop's arrivals/departures filter (#851); persisted per stop with no reload. */
    fun setArrivalDepartureFilter(filter: ArrivalDepartureFilter) {
        viewModelScope.launch { repository.setArrivalDepartureFilter(stopId, filter) }
    }

    /** Hides every currently active alert (the alerts dialog's "hide alerts" action). The reactive
     *  [state] picks up the write with no refresh. */
    fun hideAllAlerts() {
        val ids = activeSituationIds()
        if (ids.isEmpty()) return
        viewModelScope.launch { repository.hideAlerts(ids) }
    }

    /** Un-hides every alert (the "show hidden alerts" affordance): records the active alerts as
     *  explicitly shown, which reveals them even under the "hide all alerts" preference. */
    fun showHiddenAlerts() {
        val ids = activeSituationIds()
        if (ids.isEmpty()) return
        viewModelScope.launch { repository.showAlerts(ids) }
    }

    /** Hides a single alert row (the swipe gesture): records every situation id folded into the row
     *  so a hide follows the content even as the feed rotates its id. See #1593. */
    fun hideAlert(alert: AlertItem) {
        viewModelScope.launch { repository.hideAlerts(alert.situationIds.toList()) }
    }

    /** Every situation id across the currently loaded active alerts (all grouped ids, deduped). */
    private fun activeSituationIds(): List<String> = loaded.value?.activeAlerts.orEmpty().flatMapTo(mutableSetOf()) { it.situationIds }.toList()

    /** The service-alert dialog's content for an alert id (read from the last good response). */
    fun alertDetails(id: String): AlertDetails? = repository.alertDetails(id)

    /** Stamps the alert read when its dialog opens. */
    fun markAlertRead(id: String) {
        viewModelScope.launch { repository.markAlertRead(id) }
    }

    /** Hides a single alert by id (the dialog's Hide). */
    fun hideAlert(id: String) {
        viewModelScope.launch { repository.setAlertHidden(id, true) }
    }

    /** Un-hides a single alert by id (the dialog's Undo action). */
    fun unhideAlert(id: String) {
        viewModelScope.launch { repository.setAlertHidden(id, false) }
    }

    /** Hides every recorded alert (the dialog's Hide All). */
    fun hideAllRecordedAlerts() {
        viewModelScope.launch { repository.hideAllRecordedAlerts() }
    }

    private fun ArrivalsData.toContent(
        hideState: AlertHideState,
        favoriteRouteIds: Set<String>,
        hiddenRouteIds: Set<String>,
        arrivalDepartureFilter: ArrivalDepartureFilter,
        trackedRows: Set<TrackedRouteKey>
    ): ArrivalsUiState.Content {
        val shown = activeAlerts.filterNot { hideState.isHidden(it, hideAlertsByDefault) }
        val hiddenCount = activeAlerts.size - shown.size
        return ArrivalsUiState.Content(
            header = header,
            arrivals = arrivals,
            // Lift starred routes to the top (each partition stays in departure order). Done here, off
            // the live favorite set, so a star toggle re-orders the list with no re-fetch (#1707/#1751).
            routeGroups = orderRouteGroupsByFavorite(routeGroups, favoriteRouteIds),
            minutesAfter = minutesAfter,
            windowEnd = windowEnd,
            isStale = isStale,
            actions = actions,
            favoriteRouteIds = favoriteRouteIds,
            trackedRows = trackedRows,
            alerts = shown,
            hiddenAlertCount = hiddenCount,
            stopCode = stopCode,
            stopLat = stopLat,
            stopLon = stopLon,
            stopRouteIds = stopRouteIds,
            // Only routes the stop still serves: a stored id it no longer serves hides nothing, and
            // counting it would announce a hidden route the rider can't find.
            hiddenRouteIds = hiddenRouteIds intersect stopRouteIds,
            arrivalDepartureFilter = arrivalDepartureFilter
        )
    }
}
