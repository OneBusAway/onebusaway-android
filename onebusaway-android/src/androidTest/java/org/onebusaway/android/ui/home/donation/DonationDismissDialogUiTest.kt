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
package org.onebusaway.android.ui.home.donation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.R
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule

/** Exercise the dialog's actions without changing the device's donation preferences. */
class DonationDismissDialogUiTest {

    // See createUnconfinedComposeRule for why Unconfined composition is used here (issue #1792).
    @get:Rule
    val composeRule = createUnconfinedComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val remindLater = context.getString(R.string.donation_dismiss_dialog_remind_later_button)
    private val stopAsking = context.getString(R.string.donation_dismiss_dialog_stop_asking_button)
    private val back = context.getString(R.string.donation_dismiss_dialog_back_button)

    private fun showDialog(onDismissChoice: (DonationDismissChoice) -> Unit, onCancel: () -> Unit = {}) {
        composeRule.setContent {
            DonationOverlay(
                cardVisible = false,
                dismissDialogVisible = true,
                callbacks = DonationCallbacks(
                    onClose = {},
                    onLearnMore = {},
                    onDonate = {},
                    onDismissChoice = onDismissChoice,
                    onCancelDismiss = onCancel
                )
            )
        }
    }

    @Test
    fun remindInTwoWeeksSnoozes() {
        val choices = mutableListOf<DonationDismissChoice>()
        showDialog(onDismissChoice = { choices.add(it) })

        composeRule.onNodeWithText(remindLater).performScrollTo().performClick()

        composeRule.runOnIdle { assertEquals(listOf(DonationDismissChoice.REMIND_LATER), choices) }
    }

    @Test
    fun dontAskAgainStopsRequests() {
        val choices = mutableListOf<DonationDismissChoice>()
        showDialog(onDismissChoice = { choices.add(it) })

        composeRule.onNodeWithText(stopAsking).performScrollTo().performClick()

        composeRule.runOnIdle { assertEquals(listOf(DonationDismissChoice.STOP_ASKING), choices) }
    }

    @Test
    fun bothChoicesAreReachableAsButtonsAtLargeText() {
        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Box(Modifier.size(width = 240.dp, height = 200.dp)) {
                    DonationDismissContent(onDismissChoice = {})
                }
            }
        }

        for (label in listOf(remindLater, stopAsking)) {
            composeRule.onNodeWithText(label)
                .performScrollTo()
                .assertIsDisplayed()
                .assertHasClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        }
    }

    @Test
    fun backCancelsWithoutChoosing() {
        var choice: DonationDismissChoice? = null
        var cancelled = false
        showDialog(onDismissChoice = { choice = it }, onCancel = { cancelled = true })

        composeRule.onNodeWithText(back).performClick()

        composeRule.runOnIdle {
            assertEquals(true, cancelled)
            assertEquals(null, choice)
        }
    }
}
