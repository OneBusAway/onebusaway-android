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
package org.onebusaway.android.ui.report.infrastructure

import androidx.compose.material3.Surface
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.R
import org.onebusaway.android.api.adapters.asArrivalData
import org.onebusaway.android.api.contract.ArrivalDeparture
import org.onebusaway.android.app.di.PreferencesEntryPoint
import org.onebusaway.android.time.ServerTime
import org.onebusaway.android.ui.arrivals.convertArrivals
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule
import org.onebusaway.android.ui.compose.theme.ObaTheme

class ReportTripChoicesTest {
    @get:Rule
    val compose = createUnconfinedComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun upcomingFirstThenRecentDeparturesRemainSelectable() {
        val now = 1_800_000_000_000L
        val trips = listOf(-30 to "Airport", -15 to "Bellevue", 5 to "Downtown").map { (minutes, destination) ->
            val time = now + minutes * 60_000L
            checkNotNull(
                ArrivalDeparture(
                    routeShortName = if (minutes == -15) "560E" else "40",
                    tripHeadsign = destination,
                    tripId = "trip-$destination",
                    stopId = "stop",
                    scheduledArrivalTime = time,
                    scheduledDepartureTime = time
                ).asArrivalData(null)
            )
        }
        val prefs = PreferencesEntryPoint.get(context)
        val key = R.string.preference_key_show_negative_arrivals
        val previous = prefs.getBoolean(key, true)
        val arrivals = try {
            prefs.setBoolean(key, false)
            assertEquals(1, convertArrivals(context, trips, ServerTime(now), false).size)
            convertArrivals(context, trips, ServerTime(now), false, includeDeparted = true)
        } finally {
            prefs.setBoolean(key, previous)
        }
        var picked: String? = null
        compose.setContent {
            ObaTheme {
                Surface {
                    ReportTripChoices(arrivals, onChangeStop = {}) { picked = it.toTripReportContext().tripId }
                }
            }
        }

        fun top(label: String) = compose.onNodeWithText(label).fetchSemanticsNode().boundsInRoot.top
        val heading = top(context.getString(R.string.ri_recent_departures))
        assertTrue(top("Downtown") < heading)
        assertTrue(heading < top("Bellevue"))
        assertTrue(top("Bellevue") < top("Airport"))
        compose.onNodeWithText("Bellevue").performClick()
        compose.runOnIdle { assertEquals("trip-Bellevue", picked) }
    }

    @Test
    fun emptyWindowOffersAnotherStop() {
        var changeStop = false
        compose.setContent {
            ObaTheme {
                Surface {
                    ReportTripChoices(emptyList(), onChangeStop = { changeStop = true }, onPick = {})
                }
            }
        }
        compose.onNodeWithText(context.getString(R.string.ri_no_trip, 30, 65)).assertExists()
        compose.onNodeWithText(context.getString(R.string.ri_change_stop)).performClick()
        compose.runOnIdle { assertTrue(changeStop) }
    }
}
