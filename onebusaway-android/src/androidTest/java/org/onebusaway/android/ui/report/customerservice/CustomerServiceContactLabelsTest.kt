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
package org.onebusaway.android.ui.report.customerservice

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.R
import org.onebusaway.android.models.AgencyContact
import org.onebusaway.android.ui.compose.ListUiState
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule
import org.onebusaway.android.ui.compose.theme.ObaTheme

/**
 * On-device regression test for the customer service screen's contact buttons (issue #2433): each
 * email / website / phone button must carry an accessible name that says the action **and** the
 * agency. They used to be icon-only buttons with no content description, so a screen reader announced
 * every one of them as an unlabeled button.
 *
 * The agency is part of the name because the screen is a list of agencies: an action-only name would
 * be announced once per row with nothing to tell the rows apart.
 */
class CustomerServiceContactLabelsTest {

    // See createUnconfinedComposeRule for why Unconfined composition is used here (issue #1792).
    @get:Rule
    val composeRule = createUnconfinedComposeRule()

    private val metro =
        AgencyContact("1", "King County Metro", "rider@kingcounty.gov", "https://kingcounty.gov/metro", "206-555-0100")
    private val soundTransit = AgencyContact("40", "Sound Transit", null, "https://soundtransit.org", "888-555-7433")

    // Expected labels come from the app's own strings, so the test passes in any device locale.
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun emailLabel(agency: AgencyContact) = context.getString(R.string.rt_customer_service_email_agency, agency.name)
    private fun websiteLabel(agency: AgencyContact) = context.getString(R.string.rt_customer_service_website_agency, agency.name)
    private fun callLabel(agency: AgencyContact) = context.getString(R.string.rt_customer_service_call_agency, agency.name)

    private val emailed = mutableListOf<AgencyContact>()
    private val opened = mutableListOf<AgencyContact>()
    private val called = mutableListOf<AgencyContact>()

    private fun setScreen(vararg agencies: AgencyContact) {
        composeRule.setContent {
            ObaTheme {
                CustomerServiceScreen(
                    state = ListUiState.Success(agencies.toList()),
                    onRetry = {},
                    onEmail = { emailed += it },
                    onWeb = { opened += it },
                    onPhone = { called += it },
                    onBack = {}
                )
            }
        }
    }

    @Test
    fun eachContactButtonIsNamedForItsActionAndAgency() {
        setScreen(metro)

        composeRule.onNodeWithContentDescription(emailLabel(metro)).assertHasClickAction().performClick()
        composeRule.onNodeWithContentDescription(websiteLabel(metro)).assertHasClickAction().performClick()
        composeRule.onNodeWithContentDescription(callLabel(metro)).assertHasClickAction().performClick()

        assertEquals(listOf(metro), emailed)
        assertEquals(listOf(metro), opened)
        assertEquals(listOf(metro), called)
    }

    @Test
    fun buttonsOfDifferentAgenciesHaveDifferentNames() {
        setScreen(metro, soundTransit)

        composeRule.onNodeWithContentDescription(callLabel(soundTransit)).assertHasClickAction().performClick()

        assertEquals(listOf(soundTransit), called)
        composeRule.onAllNodesWithContentDescription(callLabel(metro)).assertCountEquals(1)
    }

    @Test
    fun noButtonIsOfferedForAContactTheAgencyDoesNotPublish() {
        setScreen(soundTransit)

        composeRule.onAllNodesWithContentDescription(emailLabel(soundTransit)).assertCountEquals(0)
        composeRule.onNodeWithContentDescription(websiteLabel(soundTransit)).assertHasClickAction()
    }
}
