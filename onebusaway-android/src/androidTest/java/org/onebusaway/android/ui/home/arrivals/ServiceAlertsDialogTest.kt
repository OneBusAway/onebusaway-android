/*
 * Copyright (C) 2026 Open Transit Software Foundation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package org.onebusaway.android.ui.home.arrivals

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.R
import org.onebusaway.android.time.ServerTime
import org.onebusaway.android.ui.arrivals.AlertItem
import org.onebusaway.android.ui.arrivals.ArrivalsUiState
import org.onebusaway.android.ui.arrivals.StopHeader
import org.onebusaway.android.ui.compose.components.AlertSeverity
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule

class ServiceAlertsDialogTest {

    // See createUnconfinedComposeRule for why Unconfined composition is used here (issue #1792).
    @get:Rule
    val composeRule = createUnconfinedComposeRule()

    private val hideAlertsLabel = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.stop_info_option_hide_alerts)

    private val alert = AlertItem("content", "situation", setOf("situation"), "Route detour", AlertSeverity.WARNING)

    private val content = ArrivalsUiState.Content(
        header = StopHeader("stop", "Main St", "N", false),
        arrivals = emptyList(),
        routeGroups = emptyList(),
        minutesAfter = 60,
        windowEnd = ServerTime(0),
        isStale = false,
        alerts = listOf(alert)
    )

    @Test
    fun openDialogFollowsHostWidthChanges() {
        val hostWidth = mutableStateOf(240.dp)
        composeRule.setContent {
            Box(Modifier.width(hostWidth.value)) {
                ServiceAlertsDialog(
                    content = content,
                    onShowAlert = {},
                    onHideAlert = {},
                    onShowHiddenAlerts = {},
                    onHideAllAlerts = {},
                    onDismiss = {}
                )
            }
        }

        val panel = composeRule.onNodeWithTag("focus_alert_panel")
        panel.assertWidthIsEqualTo(216.dp)
        composeRule.runOnIdle { hostWidth.value = 300.dp }
        panel.assertWidthIsEqualTo(270.dp)
        composeRule.runOnIdle { hostWidth.value = 240.dp }
        panel.assertWidthIsEqualTo(216.dp)
    }

    @Test
    fun summaryOpensTheSelectedAlert() {
        var selected: String? = null
        composeRule.setContent {
            ServiceAlertsDialog(
                content = content,
                onShowAlert = { selected = it },
                onHideAlert = {},
                onShowHiddenAlerts = {},
                onHideAllAlerts = {},
                onDismiss = {}
            )
        }

        composeRule.onNodeWithTag("focus_alert_panel").assertIsDisplayed()
        composeRule.onNodeWithText("Route detour").performClick()
        composeRule.runOnIdle { assertEquals("situation", selected) }
    }

    /**
     * "Hide alerts" is the stop-level action the retired standalone screen's menu used to hold (#1898);
     * it now lives on the dialog, which has to both perform it and close — leaving the panel up over an
     * emptied list would be the visible failure.
     */
    @Test
    fun hideAlertsHidesThemAndClosesTheDialog() {
        var hidAll = false
        var dismissed = false
        composeRule.setContent {
            ServiceAlertsDialog(
                content = content,
                onShowAlert = {},
                onHideAlert = {},
                onShowHiddenAlerts = {},
                onHideAllAlerts = { hidAll = true },
                onDismiss = { dismissed = true }
            )
        }

        composeRule.onNodeWithText(hideAlertsLabel).performClick()

        composeRule.runOnIdle {
            assertTrue(hidAll)
            assertTrue(dismissed)
        }
    }
}
