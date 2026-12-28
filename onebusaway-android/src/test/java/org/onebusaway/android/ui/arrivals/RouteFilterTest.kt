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

import org.junit.Assert.assertEquals
import org.junit.Test
import org.onebusaway.android.ui.arrivals.components.previewArrival

/** The per-stop route filter's pure rules (#2366): which rows the board shows, and what a row's menu offers. */
class RouteFilterTest {

    private fun row(routeId: String, headsign: String = "Downtown") = RouteRowGroup(listOf(previewArrival(routeId, headsign, 5, routeId = routeId)))

    private val groups = listOf(row("A"), row("B"), row("C"))

    @Test
    fun hiddenRoutesDropOut_keepingTheRestInOrder() {
        assertEquals(listOf("A", "C"), visibleRouteGroups(groups, setOf("B"), selectedKey = null).map { it.routeId })
    }

    @Test
    fun hidingOneRouteHidesBothItsDirections() {
        val twoWay = listOf(row("A", "North"), row("A", "South"), row("B"))

        assertEquals(listOf("B"), visibleRouteGroups(twoWay, setOf("A"), selectedKey = null).map { it.routeId })
    }

    @Test
    fun aRowSelectedOnTheMapShowsEvenWhenItsRouteIsHidden() {
        val selected = row("B").key

        assertEquals(listOf("A", "B", "C"), visibleRouteGroups(groups, setOf("B"), selected).map { it.routeId })
    }

    @Test
    fun nothingHidden_showsEveryRow() {
        assertEquals(groups, visibleRouteGroups(groups, emptySet(), selectedKey = null))
    }

    /** Which items [RouteFilterCallbacks.forRoute] offers, as (show only, hide, show all). */
    private fun offered(routeId: String, stopRouteIds: Set<String>, hiddenRouteIds: Set<String>): Triple<Boolean, Boolean, Boolean> {
        val actions = RouteFilterCallbacks({}, {}, {}, {}).forRoute(routeId, stopRouteIds, hiddenRouteIds)
        return Triple(actions.onShowOnly != null, actions.onHide != null, actions.onShowAll != null)
    }

    @Test
    fun unfilteredStop_offersShowOnlyAndHide_butNotShowAll() {
        assertEquals(Triple(true, true, false), offered("A", setOf("A", "B"), emptySet()))
    }

    @Test
    fun lastRouteShowing_offersNeitherShowOnlyNorHide() {
        // "Only this one" would change nothing, and hiding it would blank the board.
        assertEquals(Triple(false, false, true), offered("A", setOf("A", "B", "C"), setOf("B", "C")))
    }

    @Test
    fun singleRouteStop_offersNothing() {
        assertEquals(Triple(false, false, false), offered("A", setOf("A"), emptySet()))
    }

    @Test
    fun hiddenRouteShownBySelection_offersShowOnly_butNotHide() {
        assertEquals(Triple(true, false, true), offered("B", setOf("A", "B"), setOf("B")))
    }

    // --- The arrivals/departures filter (#851) --------------------------------------------------

    private fun timedRow(
        routeId: String,
        arrivalEnabled: Boolean = true,
        departureEnabled: Boolean = true
    ) = RouteRowGroup(
        listOf(
            previewArrival(
                routeId,
                "Downtown",
                5,
                routeId = routeId,
                arrivalEnabled = arrivalEnabled,
                departureEnabled = departureEnabled
            )
        )
    )

    @Test
    fun arrivalsOnly_keepsTheArrivingTrip_andDropsTheDepartingOne() {
        val arriving = timedRow("A", arrivalEnabled = true, departureEnabled = false)
        val departing = timedRow("B", arrivalEnabled = false, departureEnabled = true)

        assertEquals(
            listOf("A"),
            visibleRouteGroups(listOf(arriving, departing), emptySet(), null, ArrivalDepartureFilter.ARRIVALS)
                .map { it.routeId }
        )
    }

    @Test
    fun departuresOnly_keepsTheDepartingTrip_andDropsTheArrivingOne() {
        val arriving = timedRow("A", arrivalEnabled = true, departureEnabled = false)
        val departing = timedRow("B", arrivalEnabled = false, departureEnabled = true)

        assertEquals(
            listOf("B"),
            visibleRouteGroups(listOf(arriving, departing), emptySet(), null, ArrivalDepartureFilter.DEPARTURES)
                .map { it.routeId }
        )
    }

    @Test
    fun aBothWayStop_staysUnderEitherOneSidedFilter() {
        val both = timedRow("A")

        assertEquals(listOf("A"), visibleRouteGroups(listOf(both), emptySet(), null, ArrivalDepartureFilter.ARRIVALS).map { it.routeId })
        assertEquals(listOf("A"), visibleRouteGroups(listOf(both), emptySet(), null, ArrivalDepartureFilter.DEPARTURES).map { it.routeId })
    }

    @Test
    fun aGroupOnlyShowsTheTripsTheFilterAccepts() {
        val group = RouteRowGroup(
            listOf(
                previewArrival("A", "Downtown", 5, routeId = "A", tripId = "end", departureEnabled = false),
                previewArrival("A", "Downtown", 8, routeId = "A", tripId = "start", arrivalEnabled = false)
            )
        )

        val shown = visibleRouteGroups(listOf(group), emptySet(), null, ArrivalDepartureFilter.DEPARTURES)

        assertEquals(listOf("start"), shown.single().trips.map { it.tripId })
    }

    @Test
    fun aRowSelectedOnTheMapStaysEvenWhenTheFilterWouldDropEveryTrip() {
        val selected = timedRow("B", arrivalEnabled = true, departureEnabled = false).key

        assertEquals(
            listOf("A", "B"),
            visibleRouteGroups(
                listOf(
                    timedRow("A", arrivalEnabled = false, departureEnabled = true),
                    timedRow("B", arrivalEnabled = true, departureEnabled = false)
                ),
                emptySet(),
                selected,
                ArrivalDepartureFilter.DEPARTURES
            ).map { it.routeId }
        )
    }

    @Test
    fun aRowSelectedOnTheMapKeepsAllItsTripsUnderAFilter() {
        val selectedGroup = RouteRowGroup(
            listOf(
                previewArrival("A", "Downtown", 5, routeId = "A", tripId = "end", departureEnabled = false),
                previewArrival("A", "Downtown", 8, routeId = "A", tripId = "start", arrivalEnabled = false)
            )
        )

        val shown = visibleRouteGroups(
            listOf(selectedGroup),
            emptySet(),
            selectedGroup.key,
            ArrivalDepartureFilter.DEPARTURES
        )

        assertEquals(listOf("end", "start"), shown.single().trips.map { it.tripId })
    }

    @Test
    fun theStoredFilterRoundTrips_andUnknownValuesFallBackToBoth() {
        assertEquals(ArrivalDepartureFilter.BOTH, ArrivalDepartureFilter.fromStored(null))
        assertEquals(ArrivalDepartureFilter.ARRIVALS, ArrivalDepartureFilter.fromStored("ARRIVALS"))
        assertEquals(ArrivalDepartureFilter.BOTH, ArrivalDepartureFilter.fromStored("SOMETHING_ELSE"))
    }

    @Test
    fun offeredItemsActOnTheRowsRoute() {
        val calls = mutableListOf<String>()
        val actions = RouteFilterCallbacks({ calls += "only:$it" }, { calls += "hide:$it" }, { calls += "all" }, {})
            .forRoute("A", setOf("A", "B"), setOf("C"))

        actions.onShowOnly!!()
        actions.onHide!!()
        actions.onShowAll!!()

        assertEquals(listOf("only:A", "hide:A", "all"), calls)
    }
}
