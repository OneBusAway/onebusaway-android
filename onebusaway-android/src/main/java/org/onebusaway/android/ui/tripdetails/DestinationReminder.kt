/*
 * Copyright (C) 2012-2026 Paul Watts (paulcwatts@gmail.com), University of South Florida,
 * Open Transit Software Foundation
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
package org.onebusaway.android.ui.tripdetails

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.LocationSettingsStatusCodes
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.onebusaway.android.R
import org.onebusaway.android.analytics.PlausibleAnalytics
import org.onebusaway.android.app.di.AnalyticsEntryPoint
import org.onebusaway.android.location.isLocationEnabled
import org.onebusaway.android.nav.NavigationService
import org.onebusaway.android.notifications.NotificationChannels
import org.onebusaway.android.preferences.PreferencesRepository
import org.onebusaway.android.ui.compose.components.OptOutInfoDialog
import org.onebusaway.android.ui.compose.findActivity
import org.onebusaway.android.ui.compose.rememberNotificationPermissionRequest
import org.onebusaway.android.util.PermissionUtils
import org.onebusaway.android.util.runCatchingCancellable

/**
 * The destination-reminder flow (set a reminder to alight at a chosen stop), as a reusable Compose
 * action shared by [TripDetailsLauncher] and the trip-details NavHost destination. Ported faithfully
 * from the legacy `TripDetailsActivity` methods, but using `ActivityResultContracts` for the
 * location-settings resolution (instead of `startActivityForResult`/`onActivityResult`) and a
 * [DisposableEffect] for the trip-end receiver, so it works in a NavHost destination that has no
 * Activity result/lifecycle callbacks of its own.
 *
 * Returns an `(stopIndex) -> Unit` to wire to `TripDetailsRoute.onSetDestinationReminder`.
 */
@Composable
internal fun rememberDestinationReminderAction(
    viewModel: TripDetailsViewModel,
    prefsRepository: PreferencesRepository,
    tripId: String,
    stopId: String?
): (stopIndex: Int) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val activity = context.findActivity()

    // The two informational dialogs are Compose-hosted; these flags drive them (set by the
    // dialogFor*/destinationReminderBetaDialog actions below, rendered near the end of this composable).
    var showLocationModeDialog by remember { mutableStateOf(false) }
    var showBetaDialog by remember { mutableStateOf(false) }

    // The stop we are still working towards while a system prompt (location settings, location
    // permission) is in front of the user; the flow resumes from here on the result.
    var pendingStopIndex by remember { mutableStateOf<Int?>(null) }

    fun startNavigationService(serviceIntent: Intent) = runCatchingCancellable {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.applicationContext.startForegroundService(serviceIntent)
        } else {
            context.applicationContext.startService(serviceIntent)
        }
    }

    val scope = rememberCoroutineScope()
    var pendingNotificationStop by rememberSaveable { mutableStateOf<Int?>(null) }

    fun canShowCancelAction(): Boolean {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        val channel = manager.getNotificationChannel(NotificationChannels.DESTINATION_ALERT_ID)
        return channel != null && channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun dialogForLocationModeChanges() {
        showLocationModeDialog = true
    }

    fun destinationReminderBetaDialog() {
        showBetaDialog = true
    }

    fun prepareReminder(position: Int, granted: Boolean) {
        scope.launch {
            val canCancel = granted && canShowCancelAction()
            val stops = viewModel.prepareDestinationReminder(position, canCancel)
            if (stops == null) {
                val message = if (canCancel) R.string.failed_to_set_reminder else R.string.destination_reminder_notifications_required
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                return@launch
            }
            val serviceIntent = Intent(context, NavigationService::class.java).apply {
                putExtra(NavigationService.DESTINATION_ID, stops.destinationStopId)
                putExtra(NavigationService.BEFORE_STOP_ID, stops.beforeStopId)
                putExtra(NavigationService.TRIP_ID, tripId)
            }
            if (!canShowCancelAction() || startNavigationService(serviceIntent).getOrNull() == null) {
                Toast.makeText(context, R.string.failed_to_set_reminder, Toast.LENGTH_LONG).show()
                return@launch
            }
            viewModel.setDestinationId(stops.destinationStopId)
            if (!prefsRepository.getBoolean(R.string.preference_key_never_show_change_location_mode_dialog, false) &&
                !isHighAccuracyLocationMode(context)
            ) {
                dialogForLocationModeChanges()
            }
            if (!prefsRepository.getBoolean(R.string.preference_key_never_show_destination_reminder_beta_dialog, false)) {
                destinationReminderBetaDialog()
            }
            AnalyticsEntryPoint.get(context).reportUiEvent(
                PlausibleAnalytics.REPORT_DESTINATION_REMINDER_EVENT_URL,
                resources.getString(R.string.analytics_label_destination_reminder),
                resources.getString(R.string.analytics_label_destination_reminder_variant_started)
            )
            Toast.makeText(context, R.string.destination_reminder_starting, Toast.LENGTH_LONG).show()
        }
    }

    val requestNotificationPermission = rememberNotificationPermissionRequest { granted ->
        val position = pendingNotificationStop ?: return@rememberNotificationPermissionRequest
        pendingNotificationStop = null
        prepareReminder(position, granted)
    }

    fun startReminder(position: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !PermissionUtils.hasGrantedPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        ) {
            pendingNotificationStop = position
            requestNotificationPermission()
        } else {
            prepareReminder(position, granted = true)
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val position = pendingStopIndex ?: return@rememberLauncherForActivityResult
        pendingStopIndex = null
        if (grants[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            startReminder(position)
        } else {
            val message = if (grants.values.any { it }) {
                R.string.destination_reminder_precise_location_required
            } else {
                R.string.destination_reminder_location_required
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Requires ACCESS_FINE_LOCATION before starting, mirroring the itinerary entry point: the service
     * needs a precise fix to tell which stop the rider is at, so without it the reminder can never
     * fire — report that rather than toasting success for a session that will do nothing.
     */
    fun startWithLocationPermission(position: Int) {
        if (PermissionUtils.hasGrantedPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)) {
            startReminder(position)
            return
        }
        pendingStopIndex = position
        locationPermissionLauncher.launch(PermissionUtils.LOCATION_PERMISSIONS)
    }

    // Replaces startResolutionForResult(...) + onActivityResult(REQUEST_ENABLE_LOCATION).
    val locationSettingsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val position = pendingStopIndex ?: return@rememberLauncherForActivityResult
        pendingStopIndex = null
        if (result.resultCode == Activity.RESULT_OK) {
            startWithLocationPermission(position)
        }
    }

    fun askUserToTurnLocationOn() {
        @Suppress("DEPRECATION")
        val locationRequest = LocationRequest.create().apply {
            priority = LocationRequest.PRIORITY_HIGH_ACCURACY
        }
        val request = LocationSettingsRequest.Builder().addLocationRequest(locationRequest).build()
        LocationServices.getSettingsClient(context).checkLocationSettings(request)
            .addOnCompleteListener { task ->
                try {
                    task.getResult(ApiException::class.java)
                } catch (e: ApiException) {
                    if (e.statusCode == LocationSettingsStatusCodes.RESOLUTION_REQUIRED) {
                        try {
                            val resolution = (e as ResolvableApiException).resolution
                            locationSettingsLauncher.launch(
                                IntentSenderRequest.Builder(resolution.intentSender).build()
                            )
                        } catch (ignored: IntentSender.SendIntentException) {
                        } catch (ignored: ClassCastException) {
                        }
                    }
                }
            }
    }

    fun onDestinationReminderConfirmed(position: Int) {
        if (!isLocationEnabled(context)) {
            // Remember the stop so the location-settings result can resume where we left off.
            pendingStopIndex = position
            askUserToTurnLocationOn()
            return
        }
        startWithLocationPermission(position)
    }

    fun confirmDestinationReminder(position: Int) {
        MaterialAlertDialogBuilder(context)
            .setMessage(R.string.destination_reminder_dialog_msg)
            .setTitle(R.string.destination_reminder_dialog_title)
            .setPositiveButton(R.string.destination_reminder_confirm) { dialog, _ ->
                onDestinationReminderConfirmed(position)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.destination_reminder_cancel) { _, _ -> }
            .show()
    }

    if (showLocationModeDialog) {
        OptOutInfoDialog(
            title = stringResource(R.string.main_changelocationmode_title),
            icon = painterResource(android.R.drawable.ic_dialog_map),
            iconTint = colorResource(R.color.theme_primary),
            body = stringResource(R.string.main_changelocationmode),
            optOutLabel = stringResource(R.string.main_never_ask_again),
            onOptOut = {
                prefsRepository.setBoolean(
                    R.string.preference_key_never_show_change_location_mode_dialog,
                    it
                )
            },
            confirmText = stringResource(R.string.rt_yes),
            onConfirm = {
                showLocationModeDialog = false
                context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            },
            dismissText = stringResource(R.string.rt_no),
            onDismiss = { showLocationModeDialog = false },
            onDismissRequest = { showLocationModeDialog = false }
        )
    }
    if (showBetaDialog) {
        OptOutInfoDialog(
            title = stringResource(R.string.destination_reminder_beta_title),
            icon = painterResource(android.R.drawable.ic_dialog_alert),
            iconTint = colorResource(R.color.theme_primary),
            body = stringResource(R.string.destination_reminder_beta_summary),
            optOutLabel = stringResource(R.string.main_never_show_again),
            onOptOut = {
                prefsRepository.setBoolean(
                    R.string.preference_key_never_show_destination_reminder_beta_dialog,
                    it
                )
            },
            confirmText = stringResource(R.string.ok),
            onConfirm = { showBetaDialog = false },
            onDismissRequest = { showBetaDialog = false }
        )
    }

    // Clears the destination flag when the NavigationService is destroyed (trip cancelled/ended).
    // Registered for the lifetime of the hosting composable (replaces the Activity's lazy register +
    // onDestroy unregister).
    DisposableEffect(activity, viewModel) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent?.action == TripDetailsLauncher.ACTION_SERVICE_DESTROYED) {
                    viewModel.setDestinationId(null)
                }
            }
        }
        val filter = IntentFilter(TripDetailsLauncher.ACTION_SERVICE_DESTROYED)
        ContextCompat.registerReceiver(
            activity,
            receiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        onDispose { runCatching { activity.unregisterReceiver(receiver) } }
    }

    return { stopIndex -> confirmDestinationReminder(stopIndex) }
}

/**
 * Whether the device's location mode is "high accuracy". Android's location "modes" were deprecated
 * in API 28 (collapsed to a simple on/off + per-app precision); reworking this high-accuracy nudge is
 * a UX decision (tracked in #1728), and the legacy setting still reads on devices, so keep it for now.
 */
@Suppress("DEPRECATION")
private fun isHighAccuracyLocationMode(context: Context): Boolean = try {
    Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE) ==
        Settings.Secure.LOCATION_MODE_HIGH_ACCURACY
} catch (e: Settings.SettingNotFoundException) {
    false
}
