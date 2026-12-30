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
package org.onebusaway.android.ui.mylists

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.R
import org.onebusaway.android.api.data.StopArrivals as ArrivalsSnapshot
import org.onebusaway.android.api.data.StopArrivalsDataSource
import org.onebusaway.android.database.AppDatabase
import org.onebusaway.android.mock.ArrivalsFixtures
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule

class StarredStopFilterTest {

    @get:Rule
    val composeRule = createUnconfinedComposeRule()

    @Test
    fun hidingAndShowingRoutesUpdatesTheStarredStopOnRefresh() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val env = ArrivalsFixtures.load(context, "arrivals_and_departures_for_stop_hart_schedule_data")
        val data = requireNotNull(env.data)
        val snapshot = ArrivalsSnapshot(data, env.currentTime, 35)
        val source = object : StopArrivalsDataSource {
            var response = snapshot
            override suspend fun arrivals(stopId: String, minutesAfter: Int) = Result.success(response)
        }
        val stop = StopListItem(
            id = snapshot.stopId,
            name = "Nebraska Ave @ Cass St MetroRapid",
            rawDirection = "N",
            directionText = "Northbound",
            lat = 27.953998,
            lon = -82.451237,
            isFavorite = true
        )
        val route12 = "Hillsborough Area Regional Transit_12"
        val route400 = "Hillsborough Area Regional Transit_400"
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val hidden = db.stopHiddenRouteDao()
            fun refresh() = runBlocking { fetchStopBadges(context, stop, source, hidden) }
            fun hide(vararg routes: String) = runBlocking { hidden.replace(stop.id, routes.toSet()) }

            val original = refresh()
            assertEquals(listOf(route12, route400, route400), original.badges.map { it.trackable?.key?.routeId })
            val arrivals = mutableStateOf(original)
            composeRule.setContent {
                StopRow(item = stop.copy(arrivals = arrivals.value), onClick = {}, actions = emptyList())
            }
            val first = original.badges.first().text
            composeRule.onNodeWithText(first).assertIsDisplayed()

            hide(route12, "retired_route")
            val filtered = refresh()
            assertEquals(1, filtered.hiddenRouteCount)
            assertEquals(listOf(route400, route400, route400), filtered.badges.map { it.trackable?.key?.routeId })
            arrivals.value = filtered
            composeRule.onNodeWithText(first).assertDoesNotExist()
            composeRule.onNodeWithText(filtered.badges.last().text).assertIsDisplayed()

            // The stop still serves both routes, but only the hidden route has a bus due.
            val due = data.entry.arrivalsAndDepartures.filter { it.routeId == route12 }
            val next = data.copy(entry = data.entry.copy(arrivalsAndDepartures = due))
            source.response = ArrivalsSnapshot(next, env.currentTime, 35)
            arrivals.value = refresh()
            val count = context.resources.getQuantityString(R.plurals.stop_info_hidden_routes, 1, 1)
            val message = context.getString(R.string.starred_stop_no_visible_arrivals, count)
            composeRule.onNodeWithText(message).assertIsDisplayed()

            hide()
            source.response = snapshot
            arrivals.value = refresh()
            assertEquals(original.badges, arrivals.value.badges)
            composeRule.onNodeWithText(first).assertIsDisplayed()
            composeRule.onNodeWithText(message).assertDoesNotExist()
        } finally {
            db.close()
        }
    }
}
