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

import android.content.Context
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.onebusaway.android.time.ServerTime
import org.onebusaway.android.ui.arrivals.components.previewRowCallbacks
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule
import org.onebusaway.android.util.DisplayFormat

/**
 * The per-stop arrivals/departures filter's board UI (#851): the empty-board message uses
 * departures wording under a departures-only filter, and the active-filter footnote still reaches
 * the picker when the filter emptied the board (so no row menu exists).
 */
@RunWith(AndroidJUnit4::class)
class ArrivalDepartureFilterTest {

    @get:Rule
    val compose = createUnconfinedComposeRule()

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun emptyContent(filter: ArrivalDepartureFilter) = ArrivalsUiState.Content(
        header = StopHeader("stop", "Main St", null, false),
        arrivals = emptyList(),
        routeGroups = emptyList(),
        minutesAfter = 30,
        windowEnd = ServerTime(30 * 60_000L),
        isStale = false,
        arrivalDepartureFilter = filter
    )

    private fun setBoard(content: () -> ArrivalsUiState.Content, callbacks: RouteFilterCallbacks) {
        compose.setContent {
            Surface {
                ArrivalsList(
                    content = content(),
                    rowCallbacks = previewRowCallbacks(),
                    onShowAlert = {},
                    onHideAlert = {},
                    onShowHiddenAlerts = {},
                    onLoadMore = {},
                    loadingMore = MutableStateFlow(false),
                    modifier = Modifier.width(360.dp),
                    showDirection = false,
                    routeFilter = callbacks
                )
            }
        }
    }

    @Test
    fun noDeparturesMessage_coversMinutesAndHours() {
        assertEquals("No departures in the next 30 min.", DisplayFormat.getNoDeparturesMessage(context, 30))
        assertEquals("No departures in the next 1 hour and 30 min.", DisplayFormat.getNoDeparturesMessage(context, 90))
        assertEquals("No departures in the next 2 hours and 5 min.", DisplayFormat.getNoDeparturesMessage(context, 125))
    }

    @Test
    fun emptyBoard_wordsDeparturesOnlyAsNoDepartures() {
        var content by mutableStateOf(emptyContent(ArrivalDepartureFilter.DEPARTURES))
        setBoard({ content }, RouteFilterCallbacks({}, {}, {}, {}))

        compose.onNodeWithText("No departures in the next 30 min.").assertIsDisplayed()

        compose.runOnIdle { content = emptyContent(ArrivalDepartureFilter.ARRIVALS) }
        compose.onNodeWithText("No arrivals in the next 30 min.").assertIsDisplayed()

        compose.runOnIdle { content = emptyContent(ArrivalDepartureFilter.BOTH) }
        compose.onNodeWithText("No arrivals in the next 30 min.").assertIsDisplayed()
    }

    @Test
    fun activeFilterFootnoteOpensThePicker_whenTheBoardIsEmpty() {
        var picked: ArrivalDepartureFilter? = null
        val callbacks = RouteFilterCallbacks(
            onShowOnly = {},
            onHide = {},
            onShowAll = {},
            onSetArrivalDepartureFilter = { picked = it }
        )
        setBoard({ emptyContent(ArrivalDepartureFilter.ARRIVALS) }, callbacks)

        compose.onNodeWithText("Showing arrivals only").performClick()
        compose.onNodeWithText("Departures only").assertIsDisplayed()
        compose.onNodeWithText("Departures only").performClick()

        compose.runOnIdle { assertEquals(ArrivalDepartureFilter.DEPARTURES, picked) }
    }

    @Test
    fun footnoteShowBothStillClearsTheFilter() {
        var picked: ArrivalDepartureFilter? = null
        val callbacks = RouteFilterCallbacks(
            onShowOnly = {},
            onHide = {},
            onShowAll = {},
            onSetArrivalDepartureFilter = { picked = it }
        )
        setBoard({ emptyContent(ArrivalDepartureFilter.ARRIVALS) }, callbacks)

        compose.onNodeWithText("Show both").performClick()

        compose.runOnIdle { assertEquals(ArrivalDepartureFilter.BOTH, picked) }
    }
}
