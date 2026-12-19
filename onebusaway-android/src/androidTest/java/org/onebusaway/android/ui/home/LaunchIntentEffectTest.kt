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
package org.onebusaway.android.ui.home

import android.content.Context
import android.content.Intent
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.R
import org.onebusaway.android.app.di.PreferencesEntryPoint
import org.onebusaway.android.map.MapParams
import org.onebusaway.android.ui.compose.components.SearchableTopAppBar
import org.onebusaway.android.ui.compose.createUnconfinedComposeRule
import org.onebusaway.android.ui.nav.DeepLinkUris
import org.onebusaway.android.ui.nav.LAUNCH_ROOT
import org.onebusaway.android.ui.nav.NavRoutes
import org.onebusaway.android.ui.nav.navigateFromHome
import org.onebusaway.android.ui.nav.showArrivals

/** Saves a real launch effect and NavHost while collection is gated by the Activity lifecycle. */
class LaunchIntentEffectTest {
    @get:Rule val compose = createUnconfinedComposeRule()
    private lateinit var owner: LaunchLifecycleOwner
    private lateinit var channel: LaunchIntentChannel<Intent>
    private lateinit var nav: NavHostController
    private var ready = false
    private val handled = mutableListOf<Intent>()
    private val prefs = PreferencesEntryPoint.get(ApplicationProvider.getApplicationContext<Context>())
    private var savedHomeSection = 0

    @Before
    fun saveHomeSection() {
        savedHomeSection = prefs.getInt(HOME_SECTION_KEY, 0)
    }

    @After
    fun restoreHomeSection() {
        prefs.setInt(HOME_SECTION_KEY, savedHomeSection)
    }

    @Test
    fun shortcutSavedBeforeCollectionIsRoutedAfterRecreation() {
        val intent = Intent(Intent.ACTION_VIEW, DeepLinkUris.STOPS.buildUpon().appendPath("shortcut-stop").build())
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Harness(intent) }
        compose.runOnIdle {
            assertFalse(ready)
            assertTrue(handled.isEmpty())
        }
        val oldChannel = channel
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle {
            assertNotSame(oldChannel, channel)
            assertFalse(ready)
            assertTrue(handled.isEmpty())
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        compose.onNodeWithText("Arrivals board").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(ready)
            assertEquals(listOf(intent), handled)
            assertEquals("shortcut-stop", nav.currentBackStackEntry!!.arguments!!.getString(NavRoutes.ARG_STOP_ID))
            assertEquals(true, nav.currentBackStackEntry!!.savedStateHandle.get<Boolean>(LAUNCH_ROOT))
        }
    }

    @Test
    fun mapLaunchSavedBeforeCollectionReleasesTheMapGateAfterRecreation() {
        // An explicit HOME route avoids depending on the device's remembered drawer section.
        val intent = Intent().putExtra(NavRoutes.EXTRA_NAV_ROUTE, NavRoutes.HOME)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Harness(intent) }
        compose.onNodeWithText("Map screen").assertDoesNotExist()
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Map screen").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(ready)
            assertEquals(listOf(intent), handled)
        }
    }

    @Test
    fun handledLaunchRestoresTheCurrentDestinationWithoutRepeatingSideEffects() {
        val intent = Intent(Intent.ACTION_VIEW, DeepLinkUris.STOPS.buildUpon().appendPath("shortcut-stop").build())
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Harness(intent) }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Arrivals board").assertIsDisplayed()
        compose.runOnIdle { nav.navigateFromHome(NavRoutes.HOME) }
        compose.onNodeWithText("Map screen").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Map screen").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(ready)
            assertEquals(listOf(intent), handled)
        }
    }

    @Test
    fun warmLaunchesWaitUntilStartedAndAreHandledInOrderWithoutBecomingLaunchRoots() {
        val initial = Intent().putExtra(NavRoutes.EXTRA_NAV_ROUTE, NavRoutes.HOME)
        compose.setContent { Harness(initial) }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Map screen").assertIsDisplayed()
        val first = Intent(Intent.ACTION_VIEW, DeepLinkUris.STOPS.buildUpon().appendPath("first").build())
        val second = Intent(Intent.ACTION_VIEW, DeepLinkUris.STOPS.buildUpon().appendPath("second").build())
        compose.runOnIdle {
            owner.registry.currentState = Lifecycle.State.CREATED
            channel.submit(first)
            channel.submit(second)
        }
        compose.runOnIdle {
            assertEquals(listOf(initial), handled)
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        compose.onNodeWithText("Arrivals board").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(listOf(initial, first, second), handled)
            assertEquals("second", nav.currentBackStackEntry!!.arguments!!.getString(NavRoutes.ARG_STOP_ID))
            assertEquals(null, nav.currentBackStackEntry!!.savedStateHandle.get<Boolean>(LAUNCH_ROOT))
        }
    }

    @Test
    fun warmLauncherReturnKeepsSecondStopAndItsEntryState() {
        startAtSecondStop()
        val entry = nav.currentBackStackEntry
        compose.runOnIdle { entry!!.savedStateHandle["retained"] = "board state" }
        returnFromBackground(launcherIntent())
        assertSecondStop()
        compose.runOnIdle {
            assertSame(entry, nav.currentBackStackEntry)
            assertEquals("board state", entry!!.savedStateHandle.get<String>("retained"))
        }
    }

    @Test
    fun warmLauncherReturnKeepsTripStatusAndItsBackStack() {
        startAtSecondStop()
        compose.runOnIdle { nav.navigate(NavRoutes.tripDetails("selected-trip", "second-stop")) }
        compose.onNodeWithText("Trip status").assertIsDisplayed()
        val entry = nav.currentBackStackEntry
        returnFromBackground(launcherIntent())
        compose.onNodeWithText("Trip status").assertIsDisplayed()
        compose.runOnIdle {
            assertSame(entry, nav.currentBackStackEntry)
            assertEquals("selected-trip", nav.currentBackStackEntry!!.arguments!!.getString(NavRoutes.ARG_TRIP_ID))
            assertTrue(nav.popBackStack())
        }
        assertSecondStop()
    }

    @Test
    fun ordinaryBackgroundResumeKeepsSecondStop() {
        startAtSecondStop()
        returnFromBackground()
        assertSecondStop()
    }

    @Test
    fun warmLauncherReturnAndSavedStateRestoreKeepSecondStop() {
        val intent = stopIntent("first-stop")
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Harness(intent) }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Arrivals board").assertIsDisplayed()
        compose.runOnIdle { nav.navigateFromHome(NavRoutes.arrivals("second-stop")) }
        returnFromBackground(launcherIntent())
        restoration.emulateSavedInstanceStateRestore()
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        assertSecondStop()
    }

    @Test
    fun coldLauncherUsesRememberedSectionButWarmReturnKeepsBoard() {
        prefs.rememberHomeSection(NavRoutes.MY_REMINDERS)
        compose.setContent { Harness(launcherIntent()) }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Reminders").assertIsDisplayed()
        compose.runOnIdle { nav.navigateFromHome(NavRoutes.arrivals("second-stop")) }
        returnFromBackground(launcherIntent())
        assertSecondStop()
    }

    @Test
    fun warmExplicitRequestsStillOpenTheMap() {
        startAtSecondStop()
        // Even MAIN/LAUNCHER intents can carry an explicit navigation request. Do not drop these,
        // or blanket-ignore requests that resolve to HOME (map buttons and tracking notifications).
        val requests = listOf(
            launcherIntent().putExtra(NavRoutes.EXTRA_NAV_ROUTE, NavRoutes.HOME),
            launcherIntent().putExtra(MapParams.STOP_ID, "map-stop"),
            launcherIntent().putExtra(MapParams.ROUTE_ID, "map-route"),
            Intent().putExtra(MapParams.STOP_ID, "map-stop")
        )
        requests.forEach { request ->
            returnFromBackground(request)
            compose.onNodeWithText("Map screen").assertIsDisplayed()
            compose.runOnIdle {
                assertSame(request, handled.last())
                nav.navigateFromHome(NavRoutes.arrivals("second-stop"))
            }
        }
    }

    @Test
    fun listToolbarBackAndSystemBackResetRememberedSection() {
        lateinit var backDispatcher: OnBackPressedDispatcher
        compose.setContent {
            backDispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            ListBackHarness(onLaunchRootBack = {})
        }
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val upDesc = ctx.getString(R.string.navigate_up)
        val searchDesc = ctx.getString(R.string.my_search_title)
        val searchHint = ctx.getString(R.string.search_hint)
        listOf(
            NavRoutes.HOME_STARRED_STOPS,
            NavRoutes.HOME_STARRED_ROUTES,
            NavRoutes.MY_REMINDERS
        ).forEach { route ->
            // Toolbar Up arrow must return to HOME and reset the remembered start section.
            compose.runOnIdle {
                prefs.rememberHomeSection(route)
                nav.navigateFromHome(route)
            }
            compose.onNodeWithContentDescription(upDesc).performClick()
            compose.onNodeWithText("Map screen").assertIsDisplayed()
            assertEquals(NavRoutes.HOME, prefs.homeStartDestination())

            // Active search in the toolbar consumes system Back first without leaving the list.
            compose.runOnIdle {
                prefs.rememberHomeSection(route)
                nav.navigateFromHome(route)
            }
            compose.onNodeWithContentDescription(searchDesc).performClick()
            compose.onNodeWithText(searchHint).assertIsDisplayed()
            compose.runOnIdle { backDispatcher.onBackPressed() }
            compose.onNodeWithText(searchHint).assertDoesNotExist()
            compose.runOnIdle { assertEquals(route, nav.currentBackStackEntry?.destination?.route) }
            assertEquals(route, prefs.homeStartDestination())

            // Non-root system Back must return to HOME and reset the remembered start section.
            compose.runOnIdle { backDispatcher.onBackPressed() }
            compose.onNodeWithText("Map screen").assertIsDisplayed()
            assertEquals(NavRoutes.HOME, prefs.homeStartDestination())
        }
    }

    @Test
    fun arrivalsBackToRememberedListAndLaunchRootBackKeepRememberedSection() {
        lateinit var backDispatcher: OnBackPressedDispatcher
        var launchRootExited = 0
        compose.setContent {
            backDispatcher = requireNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            ListBackHarness(onLaunchRootBack = { launchRootExited++ })
        }

        // Starred stops -> Arrivals -> system Back keeps Starred stops remembered.
        compose.runOnIdle {
            prefs.rememberHomeSection(NavRoutes.HOME_STARRED_STOPS)
            nav.navigateFromHome(NavRoutes.HOME_STARRED_STOPS)
            nav.showArrivals(org.onebusaway.android.ui.nav.StopReveal("stop-1", "Stop 1"))
        }
        compose.onNodeWithText("Arrivals board").assertIsDisplayed()
        compose.runOnIdle { backDispatcher.onBackPressed() }
        compose.runOnIdle {
            assertEquals(NavRoutes.HOME_STARRED_STOPS, nav.currentBackStackEntry?.destination?.route)
        }
        assertEquals(NavRoutes.HOME_STARRED_STOPS, prefs.homeStartDestination())

        // Cold launch into a remembered list: system Back delegates to launch-root exit and keeps it.
        listOf(
            NavRoutes.HOME_STARRED_STOPS,
            NavRoutes.HOME_STARRED_ROUTES,
            NavRoutes.MY_REMINDERS
        ).forEach { route ->
            val before = launchRootExited
            compose.runOnIdle {
                prefs.rememberHomeSection(route)
                nav.navigateFromHome(route)
                nav.currentBackStackEntry!!.savedStateHandle[LAUNCH_ROOT] = true
            }
            compose.runOnIdle { backDispatcher.onBackPressed() }
            assertEquals(before + 1, launchRootExited)
            assertEquals(route, prefs.homeStartDestination())
        }
    }

    @Composable
    private fun ListBackHarness(onLaunchRootBack: () -> Unit) {
        nav = rememberNavController()
        val currentEntry by nav.currentBackStackEntryAsState()
        currentEntry?.let { entry ->
            val launchRoot by entry.savedStateHandle.getStateFlow(LAUNCH_ROOT, false).collectAsStateWithLifecycle()
            BackHandler(enabled = launchRoot, onBack = onLaunchRootBack)
        }
        NavHost(nav, startDestination = NavRoutes.HOME) {
            composable(NavRoutes.HOME) { Text("Map screen") }
            composable(NavRoutes.ARRIVALS) { Text("Arrivals board") }
            listOf(
                NavRoutes.HOME_STARRED_STOPS,
                NavRoutes.HOME_STARRED_ROUTES,
                NavRoutes.MY_REMINDERS
            ).forEach { listRoute ->
                composable(listRoute) { entry ->
                    RememberHomeOnBack(entry, nav)
                    SearchableTopAppBar(
                        title = listRoute,
                        onBack = { nav.returnToHomeSection() },
                        onSearch = {}
                    ) {}
                }
            }
        }
    }

    private fun startAtSecondStop() {
        compose.setContent { Harness(stopIntent("first-stop")) }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        compose.onNodeWithText("Arrivals board").assertIsDisplayed()
        compose.runOnIdle { nav.navigateFromHome(NavRoutes.arrivals("second-stop")) }
        assertSecondStop()
    }

    private fun assertSecondStop() {
        compose.onNodeWithText("Arrivals board").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals("second-stop", nav.currentBackStackEntry!!.arguments!!.getString(NavRoutes.ARG_STOP_ID))
        }
    }

    private fun returnFromBackground(intent: Intent? = null) {
        compose.runOnIdle {
            owner.registry.currentState = Lifecycle.State.CREATED
            intent?.let(channel::submit)
        }
        compose.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
    }

    private fun launcherIntent() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    private fun stopIntent(id: String) = Intent(Intent.ACTION_VIEW, DeepLinkUris.STOPS.buildUpon().appendPath(id).build())

    @Composable
    private fun Harness(intent: Intent) {
        // Both objects are recreated with the composition, as in a new HomeActivity instance.
        owner = remember { LaunchLifecycleOwner() }
        channel = remember { LaunchIntentChannel() }
        nav = rememberNavController()
        CompositionLocalProvider(LocalLifecycleOwner provides owner) {
            val launchReady = launchIntentEffect(nav, intent, channel.items) { handled.add(it) }
            ready = launchReady
            NavHost(nav, startDestination = NavRoutes.HOME) {
                composable(NavRoutes.HOME) {
                    if (launchReady) Text("Map screen")
                }
                composable(NavRoutes.ARRIVALS) { Text("Arrivals board") }
                composable(NavRoutes.TRIP_DETAILS) { Text("Trip status") }
                composable(NavRoutes.MY_REMINDERS) { Text("Reminders") }
            }
        }
    }

    private class LaunchLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
        override val lifecycle: Lifecycle get() = registry
    }
}
