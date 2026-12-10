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

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.serialization.Serializable
import org.onebusaway.android.time.ElapsedTime
import org.onebusaway.android.time.ServerTime
import org.onebusaway.android.time.etaMinutes
import org.onebusaway.android.util.GeoPoint
import org.onebusaway.android.util.ScheduleDeviation
import org.onebusaway.android.util.geoPointOrNull

/**
 * Arrival data fetched from the OBA API, persisted (as JSON, via [WidgetPrefs]) so the widget can
 * redraw without an API call.
 *
 * The instants are raw epoch/monotonic millis, not the app's typed [org.onebusaway.android.time.ServerTime]/
 * [org.onebusaway.android.time.ElapsedTime] — this class is the storage boundary (like
 * `StopArrivals.currentTime` itself), so a plain `Long` is the sanctioned shape here. Callers mint them
 * back into the typed domain immediately on read (see `StopTimesWidget.updateArrivalsFromCache`) rather
 * than ever comparing these raw fields against another clock directly.
 *
 * @param serverTimeAtFetchMs the OBA server's `currentTime` when this snapshot was fetched.
 * @param receivedAtElapsedMs the device's monotonic clock reading ([ElapsedClock]) at the same moment,
 * pairing the server time with a local receipt time so the server clock can be projected forward by
 * elapsed device time (#1612 — never compared against a fresh device wall time).
 * @param stopId the stop, and [routeIds] the routes, this snapshot was fetched for. Checked by [isFor] so
 * a snapshot never renders under a different config.
 * @param stopLat the stop's latitude and [stopLon] its longitude, so a tap can open the map already on
 * the stop; read them through [stopPoint]. Null on a snapshot saved before they were kept, or when the
 * response didn't describe the stop.
 * @param stopDirection the way the stop faces as OBA codes it ("N", "SW"), for the header. Null as
 * [stopLat] is, or when the stop has none.
 * @param searchedMinutes how far ahead of [serverTimeAtFetchMs] the fetch asked for arrivals, so a route
 * with none can say how long it is clear for; read it through [clearFor]. Null on a snapshot saved
 * before it was kept.
 */
@Serializable
data class WidgetArrivalSnapshot(
    val stopId: String,
    val routeIds: Set<String>,
    val serverTimeAtFetchMs: Long,
    val receivedAtElapsedMs: Long,
    val routes: List<Route>,
    val stopLat: Double? = null,
    val stopLon: Double? = null,
    val stopDirection: String? = null,
    val searchedMinutes: Int? = null
) {

    /**
     * How long ago, by the device's monotonic clock at [elapsedNow], this was fetched. Null when the
     * device has rebooted since: the monotonic clock restarts at boot, so the two readings aren't
     * comparable and there is nothing to project the server clock forward from.
     */
    fun sinceFetch(elapsedNow: ElapsedTime): Duration? = (elapsedNow - ElapsedTime(receivedAtElapsedMs)).takeIf { it >= Duration.ZERO }

    /**
     * The window, in minutes ahead, to start this stop's next fetch at, given that the arrivals board's
     * fetch starts at [defaultMinutes] and widens while it finds nothing. Where this fetch had to widen
     * and its soonest arrival is still beyond [defaultMinutes] at [now], or it found none, starting
     * again from [defaultMinutes] would only repeat the empty requests it made, a dozen or more of them
     * every minute through a night with no service. So it starts where this one ended up.
     */
    fun nextFetchWindow(now: ServerTime, defaultMinutes: Int): Int {
        val searched = searchedMinutes ?: return defaultMinutes
        val soonest = routes.flatMap { it.arrivals }.filter { it.isShownAt(now) }.minOfOrNull { ServerTime(it.displayTimeMs) - now }
        return if (soonest != null && soonest <= defaultMinutes.minutes) defaultMinutes else maxOf(searched, defaultMinutes)
    }

    /**
     * How much of the searched window is still ahead at [now]: a route with no arrivals has none for at
     * least this long. Null when the window isn't known or [now] is past its end.
     */
    fun clearFor(now: ServerTime): Duration? = searchedMinutes
        ?.let { it.minutes - (now - ServerTime(serverTimeAtFetchMs)) }
        ?.takeIf { it.isPositive() }

    /** Where the stop is, when the fetch said. */
    val stopPoint: GeoPoint? get() = geoPointOrNull(stopLat, stopLon)

    /** Whether this was fetched for [config]'s stop and routes. Names don't count, so renaming keeps it. */
    fun isFor(config: WidgetConfig): Boolean = stopId == config.stopId && routeIds == config.routeShortNames.keys

    /**
     * A single configured route with its upcoming arrivals (empty when the route has none). [color] is
     * the route's own colour for its badge, null when the agency publishes none. [routeId] is null on a
     * snapshot saved before it was kept.
     */
    @Serializable
    data class Route(val shortName: String, val arrivals: List<Arrival>, val color: Int? = null, val routeId: String? = null)

    /**
     * A single upcoming arrival. [isPredicted] is the already-resolved "does this trip have a usable
     * real-time prediction" decision (mirrors `ArrivalInfo`'s `hasPrediction`) — not re-derived from a
     * sentinel value here, since a real-time prediction can legitimately be absent without the instant
     * being some magic "unset" number (#1687). [isCanceled] trips are kept and struck through, as on
     * the arrivals board, rather than silently dropped. [tripId], [directionId] and [headsign] say which
     * trip it is, for a tap to open; the first is null when the response named none, or on a snapshot
     * saved before they were kept.
     */
    @Serializable
    data class Arrival(
        val scheduledTimeMs: Long,
        val displayTimeMs: Long,
        val isPredicted: Boolean,
        val isCanceled: Boolean,
        val tripId: String? = null,
        val directionId: Int? = null,
        val headsign: String? = null
    ) {

        /** The schedule-deviation state the board would colour this trip by. A canceled trip reads as scheduled, per its legend. */
        val status: ScheduleDeviation.Status
            get() = ScheduleDeviation.status(isRealtime = isPredicted && !isCanceled, deviation = deviation)

        /** How far off schedule the shown time is; positive is late. */
        val deviation: Duration get() = ServerTime(displayTimeMs) - ServerTime(scheduledTimeMs)

        /** Not yet due, or departed at most [DEPARTED_GRACE_MINUTES] ago. Used at both fetch and render. */
        fun isShownAt(now: ServerTime): Boolean = etaMinutes(ServerTime(displayTimeMs), now) >= -DEPARTED_GRACE_MINUTES
    }

    companion object {
        // An arrival more than this far in the past is dropped.
        private const val DEPARTED_GRACE_MINUTES = 2L
    }
}
