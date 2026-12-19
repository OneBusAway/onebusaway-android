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
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.R
import org.onebusaway.android.time.WallTime
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule
import org.onebusaway.android.util.DisplayFormat

class StarredArrivalsStatusTest {
    @get:Rule
    val composeRule = createUnconfinedComposeRule()

    @Test
    fun failedRefreshShowsStaleTimeThenErrorAndRecovers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val updatedAt = WallTime(1_000_000)
        val formattedTime = DisplayFormat.formatTime(context, updatedAt.epochMs)
        val badgeText = "40 - 5 min"
        val loaded = StopArrivals.Loaded(
            listOf(ArrivalBadge(badgeText, R.color.stop_info_ontime_fill)),
            updatedAt
        )
        val arrivals = mutableStateOf<StopArrivals>(loaded)
        composeRule.setContent {
            StopRow(
                item = StopListItem(
                    id = "1_100",
                    name = "Pine St",
                    rawDirection = null,
                    directionText = null,
                    lat = 47.61,
                    lon = -122.33,
                    isFavorite = true,
                    arrivals = arrivals.value
                ),
                onClick = {},
                actions = emptyList()
            )
        }
        val freshLabel = context.getString(R.string.starred_arrivals_updated, formattedTime)
        val staleLabel = context.getString(R.string.starred_arrivals_stale, formattedTime)
        val errorLabel = context.getString(R.string.starred_arrivals_refresh_failed)
        composeRule.onNodeWithText(freshLabel).assertIsDisplayed()
        composeRule.onNodeWithText(badgeText).assertIsDisplayed()

        composeRule.runOnIdle { arrivals.value = loaded.copy(isStale = true) }
        composeRule.onNodeWithText(staleLabel).assertIsDisplayed()
        composeRule.onNodeWithText(freshLabel).assertDoesNotExist()
        composeRule.onNodeWithText(badgeText).assertIsDisplayed()

        composeRule.runOnIdle { arrivals.value = StopArrivals.Error }
        composeRule.onNodeWithText(errorLabel).assertIsDisplayed()
        composeRule.onNodeWithText(staleLabel).assertDoesNotExist()
        composeRule.onNodeWithText(badgeText).assertDoesNotExist()

        composeRule.runOnIdle { arrivals.value = loaded.copy(badges = emptyList()) }
        composeRule.onNodeWithText(freshLabel).assertIsDisplayed()
        composeRule.onNodeWithText(errorLabel).assertDoesNotExist()
        composeRule.onNodeWithText(badgeText).assertDoesNotExist()
    }
}
