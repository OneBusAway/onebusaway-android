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
package org.onebusaway.android.ui.tripplan

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import kotlin.math.absoluteValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.ui.compose.Channel
import org.onebusaway.android.ui.compose.assertDominant
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule
import org.onebusaway.android.ui.compose.theme.ObaTheme

/**
 * On-device checks on the compact directions form (#2094). The point of that redesign was a specific
 * vertical budget — two 48dp endpoint rows over one 48dp action bar, 154dp in total, down from 216dp —
 * and a height claim is exactly the kind of thing that rots silently as the composable is edited, so
 * it's asserted here at real density rather than left in a commit message.
 *
 * The rest covers what moved rather than what shrank: the endpoint rows carry no permanent trailing
 * chrome, current-location and pick-on-map appear only once a place is being chosen, and a resolved
 * endpoint is tap-to-edit without being cleared by the tap.
 */
class TripPlanFormRenderTest {

    // See createUnconfinedComposeRule for why Unconfined composition is used here (issue #1792).
    @get:Rule
    val composeRule = createUnconfinedComposeRule()

    /** The directions card's content width on a 412dp phone: the screen less its 12dp margins. */
    private val cardWidth = 388.dp

    private val plannedState = TripPlanFormState(
        from = TripEndpoint.CurrentLocation(lat = 47.6, lon = -122.3),
        to = TripEndpoint.Geocoded("Pike Place Market", lat = 47.61, lon = -122.34),
        departNow = true,
        dateLabel = "June 10",
        timeLabel = "3:45 PM"
    )

    @Test
    fun theRestingFormFitsItsVerticalBudget() {
        renderForm(plannedState)

        val height = composeRule.onNodeWithTag(FORM).getUnclippedBoundsInRoot().height

        // 4 + 48 + 1 + 48 + 1 + 48 + 4. Each of those seven bands is rounded to whole pixels
        // independently, so the total can drift by up to seven half-pixels — expressed in dp, since
        // that is what drifts. Nothing wider: this test exists to hold the budget, not to wave at it.
        val allowance = with(composeRule.density) { (7 * 0.5f).toDp() }
        assertTrue(
            "expected the resting form to measure 154dp (±$allowance), but it was $height",
            (height - 154.dp).value.absoluteValue <= allowance.value
        )
    }

    @Test
    fun everyFormIconButtonMeetsMinimumTouchTargetWithoutOverlap() {
        renderForm(plannedState, fullCardWidth = true)

        val minTarget = 48.dp - with(composeRule.density) { 0.5f.toDp() }
        val buttons = listOf(
            TripPlanTestTags.CLOSE,
            TripPlanTestTags.REVERSE,
            TripPlanTestTags.VEHICLE_MODE,
            TripPlanTestTags.STREET_MODE,
            TripPlanTestTags.REFRESH,
            TripPlanTestTags.ADVANCED_SETTINGS
        )
        buttons.forEach { tag ->
            val b = bounds(tag)
            assertTrue(
                "$tag should be at least 48x48dp, but was ${b.width}x${b.height}",
                b.width >= minTarget && b.height >= minTarget
            )
        }

        val actionBarRow = listOf(
            TripPlanTestTags.VEHICLE_MODE,
            TripPlanTestTags.STREET_MODE,
            TripPlanTestTags.REFRESH,
            TripPlanTestTags.ADVANCED_SETTINGS
        ).map { it to bounds(it) }
        actionBarRow.zipWithNext { (leftTag, leftBounds), (rightTag, rightBounds) ->
            assertTrue(
                "$leftTag (${leftBounds.right}) overlaps $rightTag (${rightBounds.left})",
                rightBounds.left >= leftBounds.right
            )
        }

        val close = bounds(TripPlanTestTags.CLOSE)
        val reverse = bounds(TripPlanTestTags.REVERSE)
        val settings = bounds(TripPlanTestTags.ADVANCED_SETTINGS)
        assertTrue(
            "close (${close.bottom}) overlaps reverse (${reverse.top})",
            reverse.top >= close.bottom
        )
        assertTrue(
            "reverse (${reverse.bottom}) overlaps settings (${settings.top})",
            settings.top >= reverse.bottom
        )
    }

    @Test
    fun modePickersExpandToLabelsAndReportTheSelection() {
        var vehicle: VehicleMode? = null
        var street: StreetMode? = null
        renderForm(
            state = { plannedState },
            onVehicleModeSelected = { vehicle = it },
            onStreetModeSelected = { street = it }
        )

        composeRule.onNodeWithTag(TripPlanTestTags.VEHICLE_MODE).performClick()
        composeRule.onNodeWithText("Rail only").performClick()
        assertEquals(VehicleMode.RAIL, vehicle)

        composeRule.onNodeWithTag(TripPlanTestTags.STREET_MODE).performClick()
        composeRule.onNodeWithText("My own bike").performClick()
        assertEquals(StreetMode.BICYCLE, street)
    }

    @Test
    fun aResolvedEndpointShowsItsPlaceWithNoTrailingChrome() {
        renderForm(plannedState)

        composeRule.onNodeWithText("Pike Place Market").assertIsDisplayed()
        // The four per-field icon buttons the redesign retired. Their content descriptions are the only
        // thing that ever identified them, so their absence is what there is to assert.
        val pickOnMapButtons = composeRule
            .onAllNodesWithContentDescription("Pick location on map")
            .fetchSemanticsNodes()
            .size
        assertTrue(
            "pick-on-map should not be permanent field chrome, found $pickOnMapButtons",
            pickOnMapButtons == 0
        )
    }

    @Test
    fun choosingAPlaceOffersLocationAndMapBeforeTheSuggestions() {
        renderForm(
            plannedState.copy(
                from = TripEndpoint.FreeText(""),
                fromSuggestions = listOf(
                    TripEndpoint.Geocoded("Pike St & 3rd Ave", 47.61, -122.33, isTransit = true),
                    TripEndpoint.Geocoded("Pike Brewing Company", 47.60, -122.34)
                )
            )
        )

        // Focusing is enough to raise the list — no typing, which keeps the IME (and its timing) out
        // of a test that is about ordering.
        composeRule.onNodeWithTag(FROM_FIELD).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FROM_MY_LOCATION).assertIsDisplayed()
        composeRule.onNodeWithTag(FROM_PICK_ON_MAP).assertIsDisplayed()
        composeRule.onNodeWithText("Pike Brewing Company").assertIsDisplayed()

        // Ordering is the point — the actions are pinned to the *head* of the list. Visibility alone
        // would pass with them sitting below the geocoder's results.
        val firstSuggestionTop = composeRule.onNodeWithText("Pike St & 3rd Ave")
            .getUnclippedBoundsInRoot().top
        listOf(FROM_MY_LOCATION, FROM_PICK_ON_MAP).forEach { tag ->
            val actionTop = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot().top
            assertTrue(
                "$tag should precede the suggestions, but sat at $actionTop vs $firstSuggestionTop",
                actionTop < firstSuggestionTop
            )
        }
    }

    /**
     * Tapping a resolved endpoint opens it for editing but must not clear it: clearing would make the
     * form unsubmittable and drop the planned route off the map, so a stray tap would discard a plan.
     */
    @Test
    fun tappingAResolvedEndpointDoesNotClearIt() {
        var cleared = false
        renderForm(plannedState, onToQueryChange = { cleared = true })

        composeRule.onNodeWithTag(TO_FIELD).performClick()
        composeRule.waitForIdle()

        assertTrue("tapping to edit must not rewrite the endpoint", !cleared)
    }

    /**
     * Tapping a resolved endpoint has to *stay* in edit mode. The field attaches unfocused, so a naive
     * "leave edit mode when focus is lost" fires once on attach and collapses the row again — the
     * dropdown flashes open and shuts, and the endpoint can't be edited at all.
     */
    @Test
    fun tappingAResolvedEndpointStaysOpenForEditing() {
        renderForm(plannedState)

        composeRule.onNodeWithTag(TO_FIELD).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(TO_MY_LOCATION).assertIsDisplayed()
        composeRule.onNodeWithTag(TO_PICK_ON_MAP).assertIsDisplayed()
    }

    /** The same flash-and-close, from the other direction: focusing an empty field must offer them too. */
    @Test
    fun focusingAnEmptyEndpointOffersTheActionsWithoutTyping() {
        renderForm(plannedState.copy(from = TripEndpoint.FreeText("")))

        composeRule.onNodeWithTag(FROM_FIELD).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FROM_MY_LOCATION).assertIsDisplayed()
        composeRule.onNodeWithTag(FROM_PICK_ON_MAP).assertIsDisplayed()
    }

    /**
     * Naming an endpoint from the menu ends the edit. The field is a text box only while a place is
     * being chosen, so a choice that leaves it focused leaves the keyboard standing over the map with
     * nothing left for the rider to type — worst with "Your location", which they reach for precisely
     * to avoid typing. Both kinds of row are checked, since a geocoded result names the endpoint just
     * as completely. The keyboard itself isn't assertable here; the focus that raises it is.
     */
    @Test
    fun choosingFromTheMenuEndsTheEdit() {
        renderForm(
            plannedState.copy(
                from = TripEndpoint.FreeText(""),
                toSuggestions = listOf(TripEndpoint.Geocoded("Pike Brewing Company", 47.60, -122.34))
            )
        )

        composeRule.onNodeWithTag(FROM_FIELD).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FROM_MY_LOCATION).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FROM_FIELD).assertIsNotFocused()

        // The second half is also the handoff: the row is editable again after the first choice let go
        // of the focus it shares with its sibling.
        composeRule.onNodeWithTag(TO_FIELD).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Pike Brewing Company").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(TO_FIELD).assertIsNotFocused()
    }

    /**
     * The keyboard's accept key takes the top result. It used to be wired to nothing: it closed the
     * keyboard and left the endpoint as the free text the rider had typed, which no plan can be made
     * from — so the one key that says "that's the one" was the one way of leaving the field that
     * didn't name a place.
     */
    @Test
    fun theAcceptKeyTakesTheTopSuggestion() {
        val top = TripEndpoint.Geocoded("Pike St & 3rd Ave", 47.61, -122.33, isTransit = true)
        var chosen: TripEndpoint.Geocoded? = null
        renderForm(
            state = {
                plannedState.copy(
                    from = TripEndpoint.FreeText("Pike"),
                    fromSuggestions = listOf(top, TripEndpoint.Geocoded("Pike Brewing Company", 47.60, -122.34))
                )
            },
            onSelect = { slot, place -> if (slot == TripEndpointSlot.FROM) chosen = place }
        )

        composeRule.onNodeWithTag(FROM_FIELD).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FROM_FIELD).performImeAction()
        composeRule.waitForIdle()

        assertEquals("the accept key should resolve the endpoint", top, chosen)
        composeRule.onNodeWithTag(FROM_FIELD).assertIsNotFocused()
    }

    /** With nothing to accept, the key still ends the edit rather than leaving the keyboard standing. */
    @Test
    fun theAcceptKeyEndsTheEditWithNoSuggestions() {
        renderForm(plannedState.copy(from = TripEndpoint.FreeText("Pike")))

        composeRule.onNodeWithTag(FROM_FIELD).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(FROM_FIELD).performImeAction()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(FROM_FIELD).assertIsNotFocused()
    }

    @Test
    fun theActionBarStatesWhenTheTripIsFor() {
        renderForm(plannedState)

        composeRule.onNodeWithTag(TripPlanTestTags.WHEN_MODE).assertIsDisplayed()
        composeRule.onNodeWithText("now").assertIsDisplayed()
    }

    /**
     * The time menu offers the two answers a rider has — leave now, or say when — and the second is one
     * row, not the separate "Choose date…"/"Choose time…" pair it replaced (#2117). Both of those set
     * the *whole* instant from one of its halves, so pinning tomorrow evening cost two trips through
     * the menu and two re-plans.
     */
    @Test
    fun theTimeMenuPinsAnInstantInOneRow() {
        var picks = 0
        renderForm(state = { plannedState }, onPickDateTime = { picks++ })

        composeRule.onNodeWithTag(TripPlanTestTags.WHEN_TIME).performClick()
        composeRule.onNodeWithText("Choose date and time…").performClick()

        assertEquals("the one row should open the combined picker", 1, picks)
        assertEquals(
            "the split date/time rows should be gone",
            0,
            composeRule.onAllNodesWithText("Choose time…").fetchSemanticsNodes().size
        )
    }

    /**
     * A pinned instant reads time-first, and states the day only when the day needs stating (#2185).
     * The callout is the bar's one elastic slot and routinely ellipsizes, so a date the rider already
     * knows — today's — is exactly what pushes the time they opened the form for off the end.
     */
    @Test
    fun aTripLaterTodayReadsAsJustItsTime() {
        renderForm(pinnedOn(TripDay.TODAY))

        composeRule.onNodeWithText("3:45 PM").assertIsDisplayed()
        assertEquals(
            "a trip later today should not restate today's date",
            0,
            composeRule.onAllNodesWithText("June 10", substring = true).fetchSemanticsNodes().size
        )
    }

    @Test
    fun aTripTomorrowNamesTheDayInWords() {
        renderForm(pinnedOn(TripDay.TOMORROW))

        composeRule.onNodeWithText("3:45 PM").assertIsDisplayed()
        composeRule.onNodeWithText("Tomorrow").assertIsDisplayed()
    }

    @Test
    fun aTripFurtherOutFallsBackToItsDate() {
        renderForm(pinnedOn(TripDay.OTHER))

        composeRule.onNodeWithText("3:45 PM").assertIsDisplayed()
        composeRule.onNodeWithText("June 10").assertIsDisplayed()
    }

    /**
     * The day survives the bar's squeeze (#2337). As a suffix on the time it was what the ellipsis cut,
     * so a trip on another day read as a bare time — "10:45…" — with nothing saying which day. On its
     * own line under the time, a long date in the narrowest card still shows whole.
     */
    @Test
    fun aPinnedDayIsNotCutOffByTheBar() {
        renderForm(
            plannedState.copy(
                departNow = false,
                dayRelation = TripDay.OTHER,
                dateLabel = "September 24",
                timeLabel = "10:45 AM"
            ),
            fullCardWidth = true
        )

        for (text in listOf("10:45 AM", "September 24")) {
            val node = composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            assertFalse("\"$text\" should show whole, not ellipsized", layouts.single().isLineEllipsized(0))
        }
    }

    /**
     * What the shortened callout leaves out has to stay reachable: the menu it opens states the pinned
     * instant in full, above the choices, so the rider can check what the trip is pinned to without
     * opening the picker to find out.
     */
    @Test
    fun theTimeMenuStatesThePinnedInstantInFull() {
        renderForm(pinnedOn(TripDay.TODAY))

        composeRule.onNodeWithTag(TripPlanTestTags.WHEN_TIME).performClick()

        composeRule.onNodeWithTag(TripPlanTestTags.WHEN_TIME_HEADER)
            .assertTextEquals("June 10, 3:45 PM")
    }

    /** A trip anchored to "now" has no pinned instant, so there is nothing to state above the rows. */
    @Test
    fun theTimeMenuStatesNothingForANowTrip() {
        renderForm(plannedState)

        composeRule.onNodeWithTag(TripPlanTestTags.WHEN_TIME).performClick()

        composeRule.onNodeWithTag(TripPlanTestTags.WHEN_TIME_HEADER).assertDoesNotExist()
    }

    /**
     * The action bar's trailing buttons stay put whatever the time segment reads. The segment is the
     * bar's one flexible slot, so it has to both hold the buttons against the edge when the label is
     * the single word "now" and cap itself when the label is a full date and time — sharing that
     * flexibility with a weighted spacer got the first half wrong, leaving the buttons floating short
     * of the edge, and nothing caught it because both labels rendered without overflowing.
     */
    @Test
    fun theActionBarHoldsItsButtonsInPlaceWhateverTheTimeReads() {
        var departNow by mutableStateOf(true)
        renderForm(
            state = {
                plannedState.copy(
                    departNow = departNow,
                    dateLabel = "Wednesday, 30 September",
                    timeLabel = "11:45 PM"
                )
            }
        )

        val withNow = bounds(TripPlanTestTags.ADVANCED_SETTINGS).right

        departNow = false
        composeRule.waitForIdle()
        val withPinnedTime = bounds(TripPlanTestTags.ADVANCED_SETTINGS).right

        assertEquals(
            "the trailing buttons moved when the time label grew",
            withNow,
            withPinnedTime
        )
    }

    /**
     * Refresh re-plans the trip the form already states (#2135), so — unlike reverse — it belongs with
     * the rest of the trip's terms, in the action bar's trailing group and immediately before
     * additional-preferences. Position is the whole of the issue's ask, so it's asserted here.
     */
    @Test
    fun refreshSitsBetweenTheModePickersAndAdditionalPreferences() {
        renderForm(plannedState)

        val streetMode = bounds(TripPlanTestTags.STREET_MODE)
        val refresh = bounds(TripPlanTestTags.REFRESH)
        val settings = bounds(TripPlanTestTags.ADVANCED_SETTINGS)

        assertTrue(
            "refresh should sit between the street-mode picker (ending ${streetMode.right}) and " +
                "additional-preferences (starting ${settings.left}), but spanned " +
                "${refresh.left}..${refresh.right}",
            refresh.left >= streetMode.right && refresh.right <= settings.left
        )
    }

    /** The form is stateless, so what's checked is the ask — the re-plan itself is the ViewModel's. */
    @Test
    fun tappingRefreshAsksForTheSameTripAgain() {
        var refreshes = 0
        renderForm(state = { plannedState }, onRefresh = { refreshes++ })

        composeRule.onNodeWithTag(TripPlanTestTags.REFRESH).performClick()

        assertEquals("tapping refresh should ask the host to re-plan", 1, refreshes)
    }

    /**
     * A form that doesn't yet name both ends of a trip has no trip to re-plan, and asking anyway would
     * clear whatever is on screen rather than refresh it. The button stays in place (so the trailing
     * group doesn't shuffle as the form is filled in) but does nothing.
     */
    @Test
    fun refreshIsInertUntilTheFormNamesBothEnds() {
        var refreshes = 0
        renderForm(
            state = { plannedState.copy(to = TripEndpoint.FreeText("")) },
            onRefresh = { refreshes++ }
        )

        composeRule.onNodeWithTag(TripPlanTestTags.REFRESH).assertIsNotEnabled().performClick()

        assertEquals("a half-filled form has nothing to refresh", 0, refreshes)
    }

    /**
     * Reverse acts on the two endpoints, so it sits beside them rather than in the action bar (#2110);
     * close shares that trailing column (#2337), level with the origin row, which puts reverse level with
     * the destination. Clear of both fields, and each centred on its own row. Position is the whole point,
     * so it's asserted rather than left to the eye.
     */
    @Test
    fun closeAndReverseSitLevelWithTheOriginAndDestinationRows() {
        renderForm(plannedState)

        val close = bounds(TripPlanTestTags.CLOSE)
        val reverse = bounds(TripPlanTestTags.REVERSE)
        val from = bounds(FROM_FIELD)
        val to = bounds(TO_FIELD)

        for ((name, button) in listOf("close" to close, "reverse" to reverse)) {
            assertTrue(
                "$name should sit clear of both fields, but started at ${button.left} against " +
                    "${from.right} and ${to.right}",
                button.left >= from.right && button.left >= to.right
            )
        }
        // Each field fills its row's height, so its vertical span is the row's. A button is level with
        // its row when it lies inside that span and is centred on it — to within a dp, not a pixel:
        // centring a 40dp button in a 48dp slot lands on a half pixel at fractional densities, and the
        // two roundings needn't agree. A button drifted onto the divider or the other row still fails.
        for ((name, button, row) in listOf(Triple("close", close, from), Triple("reverse", reverse, to))) {
            assertTrue(
                "$name should lie within its row ${row.top}..${row.bottom}, but spans ${button.top}..${button.bottom}",
                button.top >= row.top && button.bottom <= row.bottom
            )
            val offset = (button.top + button.bottom) / 2 - (row.top + row.bottom) / 2
            assertTrue("$name should be centred on its row, but is off by $offset", offset.value.absoluteValue < 1f)
        }
    }

    /**
     * Close, reverse and additional-preferences sit in one trailing column, across two bands that lay
     * themselves out independently. The form spells that out — both bands take their width and their
     * trailing gutter from one shared modifier, and every button one size — but nothing makes a band
     * keep using either, so the alignment is still the part of the move most able to drift, and the
     * part worth pinning.
     */
    @Test
    fun trailingButtonsAreColumnAlignedWithTheActionBar() {
        renderForm(plannedState)

        assertEquals(
            "reverse should share a trailing edge with additional-preferences",
            bounds(TripPlanTestTags.ADVANCED_SETTINGS).right,
            bounds(TripPlanTestTags.REVERSE).right
        )
        assertEquals(
            "close should share a trailing edge with additional-preferences",
            bounds(TripPlanTestTags.ADVANCED_SETTINGS).right,
            bounds(TripPlanTestTags.CLOSE).right
        )
    }

    /** Leaving directions is the host's; what's checked here is the ask (#2337). */
    @Test
    fun tappingCloseFiresTheCloseCallback() {
        var closed = false
        renderForm(state = { plannedState }, onClose = { closed = true })

        composeRule.onNodeWithTag(TripPlanTestTags.CLOSE).performClick()

        assertTrue("tapping close should ask the host to leave directions", closed)
    }

    /** The form is stateless, so the swap itself is the host's; what's checked here is the ask. */
    @Test
    fun tappingReverseFiresTheReverseCallback() {
        var reversed = false
        renderForm(state = { plannedState }, onReverse = { reversed = true })

        composeRule.onNodeWithTag(TripPlanTestTags.REVERSE).performClick()

        assertTrue("tapping reverse should ask the host to swap the endpoints", reversed)
    }

    /**
     * Choosing "Your location" repeatedly has to keep resolving the endpoint. It used to work only on
     * alternate taps: the cycles that started from an already-resolved endpoint left a focused text
     * field to be torn down, and the value change that came out of that teardown was forwarded as a
     * *query* — turning the resolved endpoint back into coordinate-less free text and dropping the
     * planned route off the map.
     *
     * Driven through a state holder that mirrors TripPlanViewModel's two writes, since the bug is in
     * the round trip between them rather than in either one.
     */
    @Test
    fun repeatedlyChoosingYourLocationKeepsTheOriginResolved() {
        var from: TripEndpoint by mutableStateOf(TripEndpoint.FreeText(""))
        renderForm(
            state = { plannedState.copy(from = from) },
            // Exactly what the ViewModel does with each of these, for the origin slot.
            onQueryChange = { slot, text ->
                if (slot == TripEndpointSlot.FROM) from = TripEndpoint.FreeText(text)
            },
            onSelect = { slot, place -> if (slot == TripEndpointSlot.FROM) from = place },
            onCurrentLocation = { slot ->
                if (slot == TripEndpointSlot.FROM) {
                    from = TripEndpoint.CurrentLocation(lat = 47.6, lon = -122.3)
                }
            }
        )

        repeat(4) { attempt ->
            composeRule.onNodeWithTag(FROM_FIELD).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(FROM_MY_LOCATION).performClick()
            composeRule.waitForIdle()

            assertTrue(
                "after ${attempt + 1} selection(s) the origin should still resolve, but it was $from",
                from.hasCoordinates
            )
        }
    }

    /**
     * The rail's colour rule, one render per case (the test rule allows a single setContent).
     * Asserted as channel dominance rather than exact hex, so it holds in both themes and survives a
     * palette tweak.
     */
    @Test
    fun aChosenOriginAndDestinationReadGreenThenRed() {
        renderForm(
            plannedState.copy(
                from = TripEndpoint.Geocoded("Space Needle", lat = 47.62, lon = -122.34),
                to = TripEndpoint.Geocoded("Pike Place Market", lat = 47.61, lon = -122.34)
            )
        )

        assertDominant(railDot(row = 0), Channel.GREEN, "a chosen origin")
        assertDominant(railDot(row = 1), Channel.RED, "a chosen destination")
    }

    @Test
    fun anOriginAtTheDevicePositionReadsBlue() {
        renderForm(
            plannedState.copy(
                from = TripEndpoint.CurrentLocation(lat = 47.6, lon = -122.3),
                to = TripEndpoint.Geocoded("Pike Place Market", lat = 47.61, lon = -122.34)
            )
        )

        assertDominant(railDot(row = 0), Channel.BLUE, "an origin at the device's position")
    }

    /** Blue is about *which* place it is, not which end of the trip it sits at. */
    @Test
    fun aDestinationAtTheDevicePositionReadsBlue() {
        renderForm(
            plannedState.copy(
                from = TripEndpoint.Geocoded("Space Needle", lat = 47.62, lon = -122.34),
                to = TripEndpoint.CurrentLocation(lat = 47.6, lon = -122.3)
            )
        )

        assertDominant(railDot(row = 1), Channel.BLUE, "a destination at the device's position")
    }

    /** Where a tagged node sits in the form, for the tests that are about position. */
    private fun bounds(tag: String) = composeRule.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    /** Samples the centre of a row's rail dot. Mirrors the form's own 4dp pad / 48dp row / 1dp rule. */
    private fun railDot(row: Int): Color {
        val pixels = composeRule.onNodeWithTag(FORM).captureToImage().toPixelMap()
        val d = composeRule.density
        val x = with(d) { (RAIL_WIDTH_DP / 2).roundToPx() }
        val y = with(d) { (4.dp + 24.dp + 49.dp * row).roundToPx() }
        return pixels[x, y]
    }

    /** [plannedState] with its trip pinned to an instant that falls on [day]. */
    private fun pinnedOn(day: TripDay) = plannedState.copy(departNow = false, dayRelation = day)

    /**
     * [fullCardWidth] lays the form out at [cardWidth] even on a screen narrower than it — CI's emulator
     * is 320dp, which otherwise caps the form there. A test that measures what fits the card needs it;
     * it spills past the window's right edge, so it's off for the tests that capture pixels.
     */
    private fun renderForm(
        state: TripPlanFormState,
        onToQueryChange: (String) -> Unit = {},
        fullCardWidth: Boolean = false
    ) = renderForm(
        state = { state },
        onQueryChange = { slot, text -> if (slot == TripEndpointSlot.TO) onToQueryChange(text) },
        fullCardWidth = fullCardWidth
    )

    /** [state] is a lambda so a test can back it with its own mutable state and observe writes. */
    private fun renderForm(
        state: () -> TripPlanFormState,
        onQueryChange: (TripEndpointSlot, String) -> Unit = { _, _ -> },
        onSelect: (TripEndpointSlot, TripEndpoint.Geocoded) -> Unit = { _, _ -> },
        onCurrentLocation: (TripEndpointSlot) -> Unit = {},
        onVehicleModeSelected: (VehicleMode) -> Unit = {},
        onStreetModeSelected: (StreetMode) -> Unit = {},
        onReverse: () -> Unit = {},
        onRefresh: () -> Unit = {},
        onPickDateTime: () -> Unit = {},
        onClose: () -> Unit = {},
        fullCardWidth: Boolean = false
    ) {
        val unbounded = if (fullCardWidth) Modifier.wrapContentWidth(Alignment.Start, unbounded = true) else Modifier
        composeRule.setContent {
            ObaTheme {
                Box(unbounded.width(cardWidth).testTag(FORM)) {
                    TripPlanForm(
                        state = state(),
                        onQueryChange = onQueryChange,
                        onSelect = onSelect,
                        onCurrentLocation = onCurrentLocation,
                        onPickOnMap = {},
                        onSetArriving = {},
                        onDepartNow = {},
                        onPickDateTime = onPickDateTime,
                        availableStreetModes = StreetMode.entries,
                        onVehicleModeSelected = onVehicleModeSelected,
                        onStreetModeSelected = onStreetModeSelected,
                        onReverse = onReverse,
                        onRefresh = onRefresh,
                        onAdvancedSettings = {},
                        onClose = onClose
                    )
                }
            }
        }
    }

    private companion object {
        const val FORM = "tripPlanFormRoot"
        val RAIL_WIDTH_DP = 44.dp
        val FROM_FIELD = TripPlanTestTags.FROM_PREFIX + TripPlanTestTags.FIELD_SUFFIX
        val TO_FIELD = TripPlanTestTags.TO_PREFIX + TripPlanTestTags.FIELD_SUFFIX
        val FROM_MY_LOCATION = TripPlanTestTags.FROM_PREFIX + TripPlanTestTags.MY_LOCATION_SUFFIX
        val FROM_PICK_ON_MAP = TripPlanTestTags.FROM_PREFIX + TripPlanTestTags.PICK_ON_MAP_SUFFIX
        val TO_MY_LOCATION = TripPlanTestTags.TO_PREFIX + TripPlanTestTags.MY_LOCATION_SUFFIX
        val TO_PICK_ON_MAP = TripPlanTestTags.TO_PREFIX + TripPlanTestTags.PICK_ON_MAP_SUFFIX
    }
}
