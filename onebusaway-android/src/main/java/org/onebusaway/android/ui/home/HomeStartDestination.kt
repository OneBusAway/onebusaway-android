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

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import org.onebusaway.android.app.di.PreferencesEntryPoint
import org.onebusaway.android.map.MapParams
import org.onebusaway.android.preferences.PreferencesRepository
import org.onebusaway.android.ui.fromIntent
import org.onebusaway.android.ui.nav.IntentRouteMapper
import org.onebusaway.android.ui.nav.LAUNCH_ROOT
import org.onebusaway.android.ui.nav.NavRoutes
import org.onebusaway.android.ui.nav.navigateFromHome
import org.onebusaway.android.ui.nav.readRouteReveal
import org.onebusaway.android.ui.searchresults.SearchResultMode
import org.onebusaway.android.ui.searchresults.searchResultMode

/** Reuse March's persisted drawer selection, including values imported from SharedPreferences. */
internal const val HOME_SECTION_KEY = "selected_navigation_drawer_position"

internal fun homeSectionRoute(section: Int): String = when (section) {
    1 -> NavRoutes.HOME_STARRED_STOPS
    2 -> NavRoutes.HOME_STARRED_ROUTES
    3 -> NavRoutes.MY_REMINDERS
    else -> NavRoutes.HOME
}

internal fun PreferencesRepository.homeStartDestination(): String = homeSectionRoute(getInt(HOME_SECTION_KEY, 0))

/** Only explicit section choices change the next launch; visiting a map or a detail screen does not. */
internal fun PreferencesRepository.rememberHomeSection(route: String) {
    val section = when (route) {
        NavRoutes.HOME -> 0
        NavRoutes.HOME_STARRED_STOPS -> 1
        NavRoutes.HOME_STARRED_ROUTES -> 2
        NavRoutes.MY_REMINDERS -> 3
        else -> return
    }
    setInt(HOME_SECTION_KEY, section)
}

/**
 * Records [NavRoutes.HOME] as the remembered home section and returns to the map.
 * Used when leaving a remembered list via its toolbar navigation or non-root system Back.
 */
internal fun NavController.returnToHomeSection() {
    PreferencesEntryPoint.get(context).rememberHomeSection(NavRoutes.HOME)
    if (!popBackStack(NavRoutes.HOME, inclusive = false)) {
        navigateFromHome(NavRoutes.HOME)
    }
}

/**
 * Intercepts system Back on a remembered home list when it is not the cold-launch root so
 * returning to the map updates the remembered start section to [NavRoutes.HOME].
 */
@Composable
internal fun RememberHomeOnBack(
    entry: NavBackStackEntry,
    navController: NavHostController
) {
    val currentEntry by navController.currentBackStackEntryAsState()
    val launchRoot by entry.savedStateHandle
        .getStateFlow(LAUNCH_ROOT, false)
        .collectAsStateWithLifecycle()
    BackHandler(enabled = currentEntry?.id == entry.id && !launchRoot) {
        navController.returnToHomeSection()
    }
}

/**
 * The mapless board a tracking-card launch (#2166) should open — the watched stop, with the watched
 * route's row preselected as the map drawer would select it — or null when it should take its usual
 * map reveal. The card's PendingIntent asks for the map — the vehicles are what it cannot show — but
 * a rider in Lists mode has said stops open on the board, and that choice has the last word here as
 * it does in `NavController.openStop` (#2319). The map half of the reveal
 * (`HomeActivity.maybeRevealTrackedRouteFromIntent`) asks this same question, so the two agree.
 */
internal fun Intent.trackedStopBoardRoute(prefs: PreferencesRepository): String? {
    if (prefs.searchResultMode() != SearchResultMode.LISTS) return null
    val route = readRouteReveal() ?: return null
    val stop = FocusedStop.fromIntent(this) ?: return null
    return NavRoutes.arrivals(stop.id, stop.name, route.routeId, route.headsign)
}

/**
 * Explicit destinations win over the remembered section. A plain cold launcher opening uses that
 * section; a warm launcher return keeps the current screen (null) instead of resetting navigation.
 */
internal fun launchDestination(
    intent: Intent,
    prefs: PreferencesRepository,
    isColdLaunch: Boolean = true
): String? = IntentRouteMapper.routeForIntent(intent) ?: intent.trackedStopBoardRoute(prefs) ?: if (
    intent.action == Intent.ACTION_MAIN &&
    intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
    intent.data == null &&
    !intent.hasExtra(MapParams.STOP_ID) &&
    !intent.hasExtra(MapParams.ROUTE_ID)
) {
    if (isColdLaunch) prefs.homeStartDestination() else null
} else {
    NavRoutes.HOME
}
