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

/**
 * The per-stop arrivals/departures filter (#851): which rows the stop's own board shows, by the
 * server's `arrivalEnabled` / `departureEnabled` flags.
 *
 * At a normal stop both flags are true, so every row is both an arrival and a departure and either
 * one-sided filter still shows it. At a terminus the flags separate the two entries for a parked
 * bus: the incoming trip has `departureEnabled == false` (a trip end) and the outgoing trip has
 * `arrivalEnabled == false` (a trip start). So "Departures only" keeps the outgoing trip and drops
 * the arrival, which is what the rider at the terminus asked for.
 */
enum class ArrivalDepartureFilter {
    BOTH,
    ARRIVALS,
    DEPARTURES;

    /** True when an entry with these server flags belongs in the filtered board. */
    fun matches(arrivalEnabled: Boolean, departureEnabled: Boolean): Boolean = when (this) {
        BOTH -> true
        ARRIVALS -> arrivalEnabled
        DEPARTURES -> departureEnabled
    }

    companion object {
        /** The stored value's filter, or [BOTH] when the row is absent or holds an unknown value. */
        fun fromStored(value: String?): ArrivalDepartureFilter = entries.firstOrNull { it.name == value } ?: BOTH
    }
}
