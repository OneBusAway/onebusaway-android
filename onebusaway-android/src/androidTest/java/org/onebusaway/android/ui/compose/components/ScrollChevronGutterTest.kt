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
package org.onebusaway.android.ui.compose.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.R
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule
import org.onebusaway.android.ui.compose.theme.ObaTheme

/** Accessibility touch-target checks for [ScrollChevronGutter] (#2491). */
class ScrollChevronGutterTest {

    @get:Rule
    val composeRule = createUnconfinedComposeRule()

    @Test
    fun visibleGutterMeetsMinimumTouchTargetAndFiresClick() {
        var clicks = 0
        composeRule.setContent {
            ObaTheme {
                Box(Modifier.height(56.dp)) {
                    ScrollChevronGutter(
                        visible = true,
                        pointsRight = true,
                        contentDescriptionRes = R.string.trip_plan_options_scroll_more,
                        onClick = { clicks++ }
                    )
                }
            }
        }

        val label = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.trip_plan_options_scroll_more)
        val node = composeRule.onNodeWithContentDescription(label)
        val bounds = node.getUnclippedBoundsInRoot()
        val minTarget = 48.dp - with(composeRule.density) { 0.5f.toDp() }
        assertTrue(
            "scroll chevron gutter should be at least 48x48dp, but was ${bounds.width}x${bounds.height}",
            bounds.width >= minTarget && bounds.height >= minTarget
        )

        node.performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun hiddenGutterKeepsItsWidthWithoutExposingAClickTarget() {
        var clicks = 0
        composeRule.setContent {
            ObaTheme {
                Box(Modifier.height(56.dp)) {
                    ScrollChevronGutter(
                        visible = false,
                        pointsRight = false,
                        contentDescriptionRes = R.string.trip_plan_options_scroll_previous,
                        onClick = { clicks++ },
                        modifier = Modifier.testTag(GUTTER_TAG)
                    )
                }
            }
        }

        val gutter = composeRule.onNodeWithTag(GUTTER_TAG)
        val bounds = gutter.getUnclippedBoundsInRoot()
        val minTarget = 48.dp - with(composeRule.density) { 0.5f.toDp() }
        assertTrue(
            "hidden gutter should reserve at least 48dp width, but was ${bounds.width}",
            bounds.width >= minTarget
        )
        assertFalse(SemanticsActions.OnClick in gutter.fetchSemanticsNode().config)
        assertEquals(0, clicks)
    }

    private companion object {
        const val GUTTER_TAG = "scrollChevronGutter"
    }
}
