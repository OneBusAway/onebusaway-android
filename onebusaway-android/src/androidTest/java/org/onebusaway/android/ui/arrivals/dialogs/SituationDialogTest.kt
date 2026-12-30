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
package org.onebusaway.android.ui.arrivals.dialogs

import android.Manifest
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.UiController
import androidx.test.espresso.ViewAction
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.hamcrest.Description
import org.hamcrest.Matcher
import org.hamcrest.Matchers.containsString
import org.hamcrest.TypeSafeMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.onebusaway.android.R
import org.onebusaway.android.ui.HomeActivity
import org.onebusaway.android.ui.arrivals.AlertDetails

@RunWith(AndroidJUnit4::class)
class SituationDialogTest {

    @Before
    fun grantPermissionsAndSkipWhatsNew() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val pkg = instrumentation.targetContext.packageName
        instrumentation.uiAutomation.grantRuntimePermission(pkg, Manifest.permission.ACCESS_FINE_LOCATION)
        instrumentation.uiAutomation.grantRuntimePermission(pkg, Manifest.permission.ACCESS_COARSE_LOCATION)
        instrumentation.uiAutomation.grantRuntimePermission(pkg, Manifest.permission.POST_NOTIFICATIONS)
        org.onebusaway.android.app.di.PreferencesEntryPoint
            .get(instrumentation.targetContext)
            .setInt("whatsNewVer", Int.MAX_VALUE)
    }

    private val longHeadline =
        "Route 40, 44, and 62 rerouted off Fremont Ave N between N 34th St and N 46th St due to emergency utility construction until further notice"

    @Test
    fun longHeadlineIsNotEllipsizedAndTextIsSelectable() {
        val alert = AlertDetails(
            id = "alert-long-headline",
            summary = longHeadline,
            description = "Buses are using Aurora Ave N in both directions. Expect delays of 10 to 15 minutes during peak hours.",
            url = "https://kingcounty.gov/metro"
        )

        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                showSituationDialog(
                    activity = activity,
                    alert = alert,
                    onMarkRead = {},
                    onHide = {},
                    onUnhide = {},
                    onHideAll = {},
                    onDismiss = {},
                    showUndoSnackbar = { _, _ -> }
                )
            }

            InstrumentationRegistry.getInstrumentation().waitForIdleSync()

            onView(withText(R.string.hide)).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText(R.string.hide_all)).inRoot(isDialog()).check(matches(isDisplayed()))
            onView(withText(R.string.close)).inRoot(isDialog()).check(matches(isDisplayed()))

            onView(withText(containsString(longHeadline)))
                .inRoot(isDialog())
                .check(matches(isDisplayed()))
                .perform(assertNotEllipsizedAndSelectable())
        }
    }

    @Test
    fun emptyOrDuplicateDescriptionShowsHeadlineOnceWithoutFallback() {
        val noDesc = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.no_description_available)
        for (description in listOf("", longHeadline)) {
            val alert = AlertDetails(
                id = "alert-no-dup",
                summary = longHeadline,
                description = description,
                url = null
            )
            ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    showSituationDialog(
                        activity = activity,
                        alert = alert,
                        onMarkRead = {},
                        onHide = {},
                        onUnhide = {},
                        onHideAll = {},
                        onDismiss = {},
                        showUndoSnackbar = { _, _ -> }
                    )
                }

                InstrumentationRegistry.getInstrumentation().waitForIdleSync()

                onView(withText(containsString(longHeadline)))
                    .inRoot(isDialog())
                    .check(matches(isDisplayed()))
                    .perform(assertOccursOnceAndExcludes(longHeadline, noDesc))
            }
        }
    }

    private fun assertOccursOnceAndExcludes(needle: String, forbidden: String): ViewAction = object : ViewAction {
        override fun getConstraints(): Matcher<View> = object : TypeSafeMatcher<View>() {
            override fun describeTo(description: Description) {
                description.appendText("is a TextView")
            }

            override fun matchesSafely(item: View): Boolean = item is TextView
        }

        override fun getDescription(): String = "verify text occurs once and excludes fallback"

        override fun perform(uiController: UiController, view: View) {
            val text = (view as TextView).text.toString()
            val first = text.indexOf(needle)
            assertTrue("Expected headline in dialog text", first >= 0)
            assertEquals("Expected headline to appear only once", -1, text.indexOf(needle, first + needle.length))
            assertTrue("Did not expect '$forbidden' when summary is present", !text.contains(forbidden))
        }
    }

    private fun assertNotEllipsizedAndSelectable(): ViewAction = object : ViewAction {
        override fun getConstraints(): Matcher<View> = object : TypeSafeMatcher<View>() {
            override fun describeTo(description: Description) {
                description.appendText("is a TextView")
            }

            override fun matchesSafely(item: View): Boolean = item is TextView
        }

        override fun getDescription(): String = "verify TextView is not ellipsized and is selectable"

        override fun perform(uiController: UiController, view: View) {
            val tv = view as TextView
            val layout = tv.layout
            assertTrue("Expected TextView layout to be measured", layout != null)
            for (line in 0 until layout!!.lineCount) {
                assertEquals(
                    "Line $line should not be ellipsized",
                    0,
                    layout.getEllipsisCount(line)
                )
            }
            assertTrue("Alert text should be selectable", tv.isTextSelectable)
        }
    }
}
