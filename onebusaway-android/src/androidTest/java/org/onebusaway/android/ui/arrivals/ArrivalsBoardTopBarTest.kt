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

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.IconButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.R
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule

class ArrivalsBoardTopBarTest {
    @get:Rule val composeRule = createUnconfinedComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun narrowBoardShowsCodeInToolbarAndDirectionBelowLongNameAtLargeText() {
        val name = "International District Station & 5th Avenue South"
        val code = context.getString(R.string.stop_details_code, "14080")
        val direction = context.getString(R.string.direction_s)
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.width(320.dp)) {
                    ArrivalsBoardTopBar(
                        title = name,
                        isCustomName = false,
                        stopCode = "14080",
                        direction = "S",
                        onOpenMenu = {},
                        onSearch = {},
                        onBack = {}
                    ) {
                        // Reserve the board's star, map and overflow buttons alongside search.
                        repeat(3) { IconButton(onClick = {}) {} }
                    }
                }
            }
        }

        val back = composeRule.onNodeWithContentDescription(context.getString(R.string.navigate_up)).getUnclippedBoundsInRoot()
        val search = composeRule.onNodeWithContentDescription(context.getString(R.string.my_search_title)).getUnclippedBoundsInRoot()
        val number = composeRule.onNodeWithText(code).assertIsDisplayed()
        val bounds = number.getUnclippedBoundsInRoot()
        assertTrue(bounds.left >= minOf(back.right, search.right))
        assertTrue(bounds.right <= maxOf(back.left, search.left))

        val title = composeRule.onNodeWithText(name).assertIsDisplayed()
        val subtitle = composeRule.onNodeWithText(direction).assertIsDisplayed()
        assertTrue(bounds.bottom <= title.getUnclippedBoundsInRoot().top)
        assertTrue(subtitle.getUnclippedBoundsInRoot().top >= title.getUnclippedBoundsInRoot().bottom)
        for (line in listOf(number, title, subtitle)) {
            val node = line.fetchSemanticsNode()
            assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 1f)
        }
        val layouts = mutableListOf<TextLayoutResult>()
        title.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        assertEquals(1, layouts.single().lineCount)
        assertTrue(layouts.single().isLineEllipsized(0))
    }

    @Test
    fun searchTemporarilyReplacesCustomNameAndToolbarCode() {
        composeRule.setContent {
            ArrivalsBoardTopBar(
                title = "Home",
                isCustomName = true,
                stopCode = "1234",
                direction = null,
                onOpenMenu = {},
                onSearch = {},
                onBack = {}
            ) {}
        }

        val title = composeRule.onNodeWithContentDescription(context.getString(R.string.stop_info_custom_name_description, "Home"))
        val code = composeRule.onNodeWithText(context.getString(R.string.stop_details_code, "1234"))
        title.assertIsDisplayed()
        code.assertIsDisplayed()
        composeRule.onNodeWithContentDescription(context.getString(R.string.my_search_title)).performClick()
        title.assertDoesNotExist()
        code.assertDoesNotExist()
        composeRule.onNodeWithContentDescription(context.getString(R.string.navigate_up)).performClick()
        title.assertIsDisplayed()
        code.assertIsDisplayed()
    }
}
