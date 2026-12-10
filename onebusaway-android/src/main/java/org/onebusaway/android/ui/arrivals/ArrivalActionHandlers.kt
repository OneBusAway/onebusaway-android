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

import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.onebusaway.android.R
import org.onebusaway.android.app.di.DatabaseEntryPoint
import org.onebusaway.android.app.di.FirebaseMessagingEntryPoint
import org.onebusaway.android.app.di.TripTrackingEntryPoint
import org.onebusaway.android.map.ShowRouteRequest
import org.onebusaway.android.tracking.TrackedRoute
import org.onebusaway.android.tracking.TrackedRouteKey
import org.onebusaway.android.ui.arrivals.dialogs.showSituationDialog
import org.onebusaway.android.ui.compose.components.RouteBadge
import org.onebusaway.android.ui.nav.ReminderEditorArgs
import org.onebusaway.android.ui.report.infrastructure.DefaultIssueType
import org.onebusaway.android.ui.report.infrastructure.InfrastructureIssueLauncher
import org.onebusaway.android.ui.tracking.toggleRouteTracking
import org.onebusaway.android.ui.tripdetails.TripDetailsLauncher
import org.onebusaway.android.ui.tripinfo.TripInfoLauncher
import org.onebusaway.android.util.ExternalIntents
import org.onebusaway.android.util.PreferenceUtils

/**
 * Builds the [ArrivalActionHandler] shared by the standalone arrivals activity and the map panel.
 * The only behavioral difference is [revealRoute]: the standalone launches HomeActivity in
 * route mode, while the panel drives the existing map. Everything else (favorite/alert dialogs,
 * navigation, report flow) is identical, so it lives here once.
 */
fun createArrivalActionHandler(
    activity: AppCompatActivity,
    viewModel: ArrivalsViewModel,
    currentContent: () -> ArrivalsUiState.Content?,
    // Shows a route on the map for the given request — stop/direction-scoped or not, per the caller.
    // The standalone launches HomeActivity in route mode; the panel drives the existing map.
    revealRoute: (ArrivalInfo, ShowRouteRequest) -> Unit,
    // How to show the alert hide/undo snackbar — supplied by the host so the dialog isn't tied to a
    // specific View (the standalone activity anchors to its root; Compose hosts use a SnackbarHost).
    showUndoSnackbar: (visuals: UndoSnackbarVisuals, onAction: (() -> Unit)?) -> Unit,
    // How to open trip details — defaults to launching TripDetailsActivity (standalone/sheet hosts);
    // the in-NavHost arrivals destination overrides it to navigate to the trip-details destination.
    onShowTrip: (tripId: String, stopId: String) -> Unit = { tripId, stopId ->
        TripDetailsLauncher.Builder(activity, tripId)
            .setStopId(stopId)
            .setScrollMode(TripDetailsLauncher.SCROLL_MODE_STOP)
            .start()
    },
    // How to open the reminder editor for an arrival's trip context — defaults to re-entering
    // HomeActivity via the launcher facade (standalone hosts); the in-NavHost arrivals sites
    // override it to navigate the TRIP_INFO destination directly.
    onEditReminder: (args: ReminderEditorArgs) -> Unit = { args ->
        TripInfoLauncher.start(activity, args)
    }
): ArrivalActionHandler = object : ArrivalActionHandler {

    override fun onRouteFavorite(actions: ArrivalActions) {
        // A plain wholesale toggle now (no this-stop/all-stops dialog): the star write +
        // route-details fetch live in the repository. Star the route if it isn't already.
        viewModel.toggleRouteFavorite(actions)
    }

    override fun onShowVehiclesOnMap(arrival: ArrivalInfo) {
        recordRoute(arrival)
        // A row-body tap frames the route scoped to this stop: pass the arrival's stop so route mode shows
        // only the direction (stops + vehicles) serving it, but no focusTripId — the vehicle+stop zoom is
        // the ETA pill's job ([onFocusVehicleOnMap]).
        revealRoute(
            arrival,
            ShowRouteRequest(
                arrival.routeId,
                arrival.stopId,
                initialDirectionId = arrival.directionId
            )
        )
    }

    override fun onShowRouteOnMap(arrival: ArrivalInfo) {
        recordRoute(arrival)
        // Bare request — no stop/direction scoping and no focusTripId (those make the row/pill variants
        // stop-scoped) — so it mirrors NavController.revealRouteOnMap(routeId), the search-bar path.
        revealRoute(arrival, ShowRouteRequest(arrival.routeId))
    }

    override fun onFocusVehicleOnMap(arrival: ArrivalInfo) {
        recordRoute(arrival)
        // The ETA-pill tap: same route + direction as the row, plus the trip so the map fits that
        // arrival's live vehicle together with this stop. When no live vehicle is running the trip (or a
        // partial response carries no tripId to key on), RouteMapController drops the focus silently — no
        // camera move, no toast (#1992). The ETA strip's "on the map" pin already tells the user which
        // pills reframe on tap, so a miss is expected rather than an error to announce.
        val tripId = arrival.tripId.ifBlank { null }
        revealRoute(
            arrival,
            ShowRouteRequest(
                arrival.routeId,
                arrival.stopId,
                focusTripId = tripId,
                initialDirectionId = arrival.directionId
            )
        )
    }

    override fun onShowTripStatus(arrival: ArrivalInfo) {
        recordRoute(arrival)
        onShowTrip(arrival.tripId, arrival.stopId)
    }

    /** Records the route in recents/search before navigating (the legacy DBUtil.addRouteToDB). */
    fun recordRoute(arrival: ArrivalInfo) {
        DatabaseEntryPoint.get(activity).routeRecorder()
            .recordFromArrival(arrival.routeId, arrival.shortName, arrival.routeLongName, arrival.headsign)
    }

    override fun onSetReminder(arrival: ArrivalInfo) {
        if (!FirebaseMessagingEntryPoint.get(activity).hasPushToken()) {
            Toast.makeText(activity, R.string.reminder_not_enabled, Toast.LENGTH_SHORT).show()
            return
        }
        // A partial/omitted API response can leave tripId/stopId blank (they default to ""); the editor
        // can't open without both, so bail with a toast rather than tripping ReminderEditorArgs' require().
        if (arrival.tripId.isBlank() || arrival.stopId.isBlank()) {
            Toast.makeText(activity, R.string.failed_to_set_reminder, Toast.LENGTH_SHORT).show()
            return
        }
        onEditReminder(
            ReminderEditorArgs(
                tripId = arrival.tripId,
                stopId = arrival.stopId,
                routeId = arrival.routeId,
                routeName = arrival.shortName,
                stopName = currentContent()?.header?.name.orEmpty(),
                headsign = arrival.headsign,
                departTime = arrival.reminderDepartureTime.epochMs,
                stopSequence = arrival.stopSequence,
                serviceDate = arrival.serviceDate,
                vehicleId = arrival.vehicleId,
                serverNowMs = arrival.serverNow.epochMs
            )
        )
    }

    /** Starts or stops the live countdown notification for this whole route row (#2166). */
    override fun onToggleTracking(arrival: ArrivalInfo) {
        val content = currentContent()
        val deploymentKey = TripTrackingEntryPoint.store(activity).currentDeploymentKey
        val route = arrival.toTrackedRoute(
            stopName = content?.header?.name.orEmpty(),
            stopLat = content?.stopLat ?: 0.0,
            stopLon = content?.stopLon ?: 0.0,
            deploymentKey = deploymentKey
        )
        if (route == null) {
            // A partial/omitted API response leaves tripId or stopId blank, and neither can be
            // resolved against a later response — so there is nothing to follow. Refuse up front
            // rather than tracking something that could never be matched again.
            Toast.makeText(activity, R.string.trip_tracking_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        activity.toggleRouteTracking(route)
    }

    override fun onShowRouteSchedule(scheduleUrl: String) {
        ExternalIntents.goToUrl(activity, scheduleUrl)
    }

    override fun onReportArrivalProblem(actions: ArrivalActions) {
        val content = currentContent() ?: return
        val arrival = content.arrivals.firstOrNull { it.tripId == actions.tripId } ?: return
        InfrastructureIssueLauncher.startWithService(
            activity,
            DefaultIssueType.TRIP,
            content.header.stopId,
            content.header.name,
            content.stopCode,
            content.stopLat,
            content.stopLon,
            arrival.toTripReportContext(),
            actions.agencyName,
            actions.blockId
        )
    }

    override fun onShowAlert(alertId: String) {
        val alert = viewModel.alertDetails(alertId) ?: return
        showSituationDialog(
            activity = activity,
            alert = alert,
            onMarkRead = { viewModel.markAlertRead(alertId) },
            onHide = { viewModel.hideAlert(alertId) },
            onUnhide = { viewModel.unhideAlert(alertId) },
            onHideAll = {
                viewModel.hideAllRecordedAlerts()
                PreferenceUtils.saveBoolean(
                    activity.getString(R.string.preference_key_hide_alerts),
                    true
                )
            },
            onDismiss = { isAlertHidden -> if (isAlertHidden) viewModel.manualRefresh() },
            showUndoSnackbar = showUndoSnackbar
        )
    }

    override fun onHideAlert(alert: AlertItem) {
        viewModel.hideAlert(alert)
    }

    override fun onHideRoute(routeId: String) {
        // Named by the badge its row wears (short name + route color); a route the feed gives no short
        // name gets the plain message.
        val badge = currentContent()?.let { content ->
            val representative = content.routeGroups.firstOrNull { it.routeId == routeId }?.representative
            representative?.shortName?.takeIf { it.isNotBlank() }
                ?.let { RouteBadge(it, content.actions[representative.tripId]?.routeColor) }
        }
        viewModel.hideRoute(routeId)
        val visuals = UndoSnackbarVisuals(
            message = badge?.let { activity.getString(R.string.route_hidden_named_snackbar_text, it.shortName) }
                ?: activity.getString(R.string.route_hidden_snackbar_text),
            actionLabel = activity.getString(R.string.alert_hidden_snackbar_action),
            routeMention = badge?.let { RouteMention.of(activity.getString(R.string.route_hidden_named_snackbar_text), it) }
        )
        showUndoSnackbar(visuals) { viewModel.unhideRoute(routeId) }
    }

    override fun onReportStopProblem() {
        val content = currentContent() ?: return
        InfrastructureIssueLauncher.startWithService(
            activity,
            DefaultIssueType.STOP,
            content.header.stopId,
            content.header.name,
            content.stopCode,
            content.stopLat,
            content.stopLon
        )
    }
}

/**
 * The route row this arrival belongs to (#2166), or null when the response named no stop or route to
 * key on — the tracking service re-resolves the row against every later response by exactly that
 * quadruple, so a row with a blank part could never be found again.
 *
 * Defined on the arrival rather than on [RouteRowGroup] because both surfaces that offer tracking
 * reach it through one: the drawer's row menu via its representative, and a My Lists arrival badge,
 * which *is* a single arrival but identifies the same row.
 */
internal fun ArrivalInfo.trackedRouteKey(deploymentKey: String): TrackedRouteKey? = if (stopId.isBlank() || routeId.isBlank() || deploymentKey.isBlank()) {
    null
} else {
    TrackedRouteKey(
        stopId = stopId,
        routeId = routeId,
        headsign = headsign.orEmpty(),
        deploymentKey = deploymentKey
    )
}

/** This arrival's route row as a trackable session, or null when it cannot be tracked. */
internal fun ArrivalInfo.toTrackedRoute(
    stopName: String,
    stopLat: Double,
    stopLon: Double,
    deploymentKey: String
): TrackedRoute? = trackedRouteKey(deploymentKey)?.let { key ->
    TrackedRoute(
        key = key,
        routeName = lineName,
        stopName = stopName,
        stopLat = stopLat,
        stopLon = stopLon
    )
}
