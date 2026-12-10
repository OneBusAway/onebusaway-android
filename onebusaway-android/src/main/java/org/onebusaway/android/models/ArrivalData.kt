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
package org.onebusaway.android.models

import org.onebusaway.android.time.ServerTime

/**
 * The arrival fields the display model (`ArrivalInfo`) computes from, abstracted from the wire type.
 * api adapts the arrivals fetch into these (`DtoArrivalData`). The arrival/departure instants
 * are server-clock [ServerTime] (#1620) so the ETA subtraction against a server "now" can't be mixed
 * with a device clock; `serviceDate` stays a raw Long service-day identifier.
 */
interface ArrivalData {
    val routeId: String
    val tripId: String

    /** GTFS direction id resolved from the trip reference, or null when the feed omits it. */
    val directionId: Int? get() = null
    val stopId: String
    val headsign: String?
    val shortName: String?
    val routeLongName: String?
    val stopSequence: Int
    val serviceDate: Long
    val vehicleId: String?
    val predicted: Boolean
    val scheduledArrivalTime: ServerTime

    /** The real-time predicted arrival, or null when the server gave no usable prediction (#1687). */
    val predictedArrivalTime: ServerTime?
    val scheduledDepartureTime: ServerTime

    /** The real-time predicted departure, or null when the server gave no usable prediction (#1687). */
    val predictedDepartureTime: ServerTime?
    val status: Status?
    val frequency: FrequencyWindow?

    /** Ids of the service alerts (situations) that reference this specific arrival, resolved against
     *  the response's references pool. Empty when the arrival carries no per-trip alert. */
    val situationIds: List<String>
    val historicalOccupancy: Occupancy?
    val predictedOccupancy: Occupancy?

    /** Real-time fields, for the report context; defaults when there is no trip status. */
    val hasTripStatus: Boolean
    val scheduleDeviation: Long
    val lastKnownLat: Double?
    val lastKnownLon: Double?

    /**
     * True when a live vehicle is **actively serving this exact trip** right now and has reported a
     * plottable position — i.e. the trip status's active trip is this arrival's trip and it carries a
     * last-known-location/position. That is precisely the condition under which the map can draw a marker
     * for the trip (keyed by its active trip id), so tapping the arrival's ETA pill would reframe the map
     * to that vehicle (#1992). Distinct from [predicted], which is the bare real-time flag with no
     * location requirement (a schedule-deviation-only prediction is [predicted] but not this). Defaults
     * false for arrival sources that carry no trip-status detail.
     */
    val hasPlottableVehicle: Boolean get() = false
}

/** Headway-based (exact_times=0) service window; server-clock bounds, [headway] in seconds. */
data class FrequencyWindow(val startTime: ServerTime, val endTime: ServerTime, val headway: Long)

/**
 * The instants a stop shows for one arrival, as [resolveTimes] decides them.
 *
 * @param isArrival false at a trip's first stop, where the departure is what's shown
 * @param scheduled the scheduled arrival (or departure)
 * @param predictedTime the predicted counterpart as the server sent it, whether or not it is usable
 * @param hasPrediction whether [display] is a real-time prediction rather than the schedule
 * @param display the instant to show: the prediction when there is a usable one, else [scheduled]
 */
class ArrivalTimes(
    val isArrival: Boolean,
    val scheduled: ServerTime,
    val predictedTime: ServerTime?,
    val hasPrediction: Boolean,
    val display: ServerTime
)

/**
 * Which of this arrival's instants a stop shows. The one place this is decided, so every surface that
 * lists the trip (the arrivals board, the home screen widget) names the same time for it.
 *
 * A trip's first stop shows its departure; every other stop its arrival. A prediction is only usable
 * when the server actually gave one: a closed stop keeps `predicted:true` but suppresses the near-term
 * prediction (decoded to a null instant at the wire→domain boundary, issue #1687), and keying off the
 * boolean alone would treat that missing instant as a time.
 */
fun ArrivalData.resolveTimes(): ArrivalTimes {
    val isArrival = stopSequence != 0
    val scheduled = if (isArrival) scheduledArrivalTime else scheduledDepartureTime
    val predictedTime = if (isArrival) predictedArrivalTime else predictedDepartureTime
    val usablePrediction = predictedTime.takeIf { predicted }
    return ArrivalTimes(
        isArrival = isArrival,
        scheduled = scheduled,
        predictedTime = predictedTime,
        hasPrediction = usablePrediction != null,
        display = usablePrediction ?: scheduled
    )
}
