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
package org.onebusaway.android.api.data

import android.util.Log
import javax.inject.Inject
import org.onebusaway.android.api.adapters.DtoRoute
import org.onebusaway.android.api.adapters.DtoStop
import org.onebusaway.android.api.adapters.DtoTrip
import org.onebusaway.android.api.adapters.asArrivalData
import org.onebusaway.android.api.contract.ArrivalsForStop
import org.onebusaway.android.api.contract.EntryWithReferences
import org.onebusaway.android.api.contract.SituationReference
import org.onebusaway.android.api.net.ObaApiProvider
import org.onebusaway.android.api.requireData
import org.onebusaway.android.models.ArrivalData
import org.onebusaway.android.models.FocusedTrip
import org.onebusaway.android.models.ObaRoute
import org.onebusaway.android.models.ObaSituation
import org.onebusaway.android.models.ObaStop
import org.onebusaway.android.models.ObaTrip

/**
 * A resolved snapshot of a stop's arrivals-and-departures: the [arrivals] plus the references the
 * UI projection needs, all exposed as the `models` interfaces ([ObaStop]/[ObaRoute]/[ObaTrip]/
 * [ObaSituation]) so the arrivals feature never touches a wire DTO. The wire envelope stays private
 * to this class.
 */
class StopArrivals internal constructor(
    private val data: EntryWithReferences<ArrivalsForStop>,
    /** The server `currentTime` of this response (epoch millis). */
    val currentTime: Long,
    /** The effective minutes-after window this response was fetched with. */
    val minutesAfter: Int
) {
    private val refs get() = data.references
    private val entry get() = data.entry

    val stopId: String get() = entry.stopId

    /** The focused stop, or null when the references don't include it. */
    val stop: ObaStop? get() = refs.stop(stopId)?.let(::DtoStop)

    /**
     * The arrivals/departures, adapted to the [ArrivalData] model (display-ready), with unrecoverable
     * corrupt timestamps dropped and duplicate trip instances collapsed (see
     * [collapseDuplicateTripInstances] / #1710 / #2012). Downstream may rely on
     * `(tripId, serviceDate, stopSequence)` being unique across this list — the ETA strip keys its
     * pills by exactly that triple.
     */
    val arrivals: List<ArrivalData>
        get() = entry.arrivalsAndDepartures.mapNotNull {
            it.asArrivalData(refs.trip(it.tripId)?.directionId?.toIntOrNull())
        }
            .collapseDuplicateTripInstances { tripId -> refs.trip(tripId)?.blockId }

    /** Every referenced route (for the map overlay). */
    val routes: List<ObaRoute> get() = refs.routes.map(::DtoRoute)

    /** True only when at least one wire row survives adaptation into a displayable arrival. */
    val hasArrivals: Boolean get() = arrivals.isNotEmpty()

    /** Resolves a route from the references pool by id, or null when absent. */
    fun route(id: String): ObaRoute? = refs.route(id)?.let(::DtoRoute)

    /** Resolves a route's agency name from the references pool, or null. */
    fun agencyName(id: String): String? = refs.agency(id)?.name

    /** Resolves a trip from the references pool by id (for its block id), or null. */
    fun trip(id: String): ObaTrip? = refs.trip(id)?.let(::DtoTrip)

    /** Resolves the displayed arrivals to exact trips without expanding through route membership. */
    fun focusedTrips(trips: Iterable<Pair<String, String>>): Set<FocusedTrip> = trips.mapNotNullTo(LinkedHashSet()) { (rawTripId, routeId) ->
        val tripId = rawTripId.takeIf(String::isNotBlank) ?: return@mapNotNullTo null
        val trip = trip(tripId)
        FocusedTrip(
            tripId = tripId,
            routeId = routeId,
            shapeId = trip?.shapeId?.takeIf(String::isNotBlank),
            routeColor = route(routeId)?.color,
            directionId = refs.trip(tripId)?.directionId?.toIntOrNull()
        )
    }

    /** Resolves a situation (service alert) from the references pool by id, or null. */
    fun situation(id: String): ObaSituation? = refs.situation(id)?.let(::DtoSituation)

    /**
     * All situations (service alerts) for the stop: the stop/agency-level alerts the entry references
     * directly, plus every route-specific alert referenced by an arrival. De-duplicated by id, order
     * preserved. (Ports the former `SituationUtils.getAllSituations`; see #700.)
     */
    fun situations(): List<ObaSituation> {
        val arrivalSituationIds = entry.arrivalsAndDepartures.flatMap { it.situationIds }
        // Stop-level alerts first, then the per-arrival alerts, de-duplicated by id.
        return (entry.situationIds + arrivalSituationIds)
            .distinct()
            .mapNotNull { refs.situation(it) }
            .map(::DtoSituation)
    }
}

/** Fetches a stop's arrivals-and-departures and resolves it to the [StopArrivals] model. */
interface StopArrivalsDataSource {

    /**
     * One arrivals fetch at [minutesAfter]. [Result.failure] (IO / HTTP / non-OK code via
     * [requireData]) rather than throwing; the caller owns the widen-on-empty + stale-fallback policy.
     */
    suspend fun arrivals(stopId: String, minutesAfter: Int): Result<StopArrivals>
}

/**
 * [StopArrivalsDataSource.arrivals] at [minutesAfter], asked again [step] minutes wider while the stop
 * comes back with no arrivals, up to [maxMinutesAfter]. Only an empty answer widens: a wider window
 * can't fix a failed request (#2410), so a failure is returned as it came. The one widen-on-empty
 * policy, shared by the arrivals board and the home screen widget so they can't drift apart.
 */
suspend fun StopArrivalsDataSource.arrivalsWidenedWhileEmpty(
    stopId: String,
    minutesAfter: Int,
    step: Int,
    maxMinutesAfter: Int
): Result<StopArrivals> {
    var minutes = minutesAfter
    var result: Result<StopArrivals>
    do {
        result = arrivals(stopId, minutes)
        if (result.getOrNull()?.hasArrivals != false) break
        minutes += step
    } while (minutes <= maxMinutesAfter)
    return result
}

class DefaultStopArrivalsDataSource @Inject constructor(
    private val api: ObaApiProvider
) : StopArrivalsDataSource {

    override suspend fun arrivals(stopId: String, minutesAfter: Int): Result<StopArrivals> = api.call {
        val envelope = it.arrivalsAndDeparturesForStop(stopId, minutesAfter)
        StopArrivals(envelope.requireData(), serverNowOrDeviceClock(envelope.currentTime), minutesAfter)
    }.onFailure { Log.e(TAG, "arrivals($stopId) failed", it) }

    private companion object {
        const val TAG = "StopArrivalsDataSource"
    }
}

/** Presents a [SituationReference] DTO as the [ObaSituation] model interface. */
internal class DtoSituation(private val s: SituationReference) : ObaSituation {
    override val id: String get() = s.id
    override val summary: String? get() = s.summary.value
    override val description: String? get() = s.description.value
    override val url: String? get() = s.url.value
    override val severity: String? get() = s.severity
    override val advice: String? get() = null
    override val reason: String? get() = null
    override val creationTime: Long get() = 0
    override val allAffects: Array<ObaSituation.AllAffects>
        get() = s.allAffects.map { Affects(it.routeId) }.toTypedArray()
    override val consequences: Array<ObaSituation.Consequence> get() = emptyArray()
    override val activeWindows: Array<ObaSituation.ActiveWindow>
        // Normalize the polymorphic seconds-or-millis wire values to millis here so the domain model
        // is unambiguously millis downstream (see situationEpochToMillis).
        get() = s.activeWindows
            .map { Window(situationEpochToMillis(it.from), situationEpochToMillis(it.to)) }
            .toTypedArray()

    private class Affects(override val routeId: String?) : ObaSituation.AllAffects {
        override val directionId: String? get() = null
        override val stopId: String? get() = null
        override val tripId: String? get() = null
        override val applicationId: String? get() = null
        override val agencyId: String? get() = null
    }

    private class Window(override val from: Long, override val to: Long) : ObaSituation.ActiveWindow
}
