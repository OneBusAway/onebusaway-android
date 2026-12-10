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
package org.onebusaway.android.ui.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.core.os.BundleCompat
import dagger.hilt.android.EntryPointAccessors
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import org.onebusaway.android.R
import org.onebusaway.android.app.di.PreferencesEntryPoint
import org.onebusaway.android.app.di.WidgetEntryPoint
import org.onebusaway.android.map.MapParams
import org.onebusaway.android.time.ElapsedTime
import org.onebusaway.android.time.ServerTime
import org.onebusaway.android.ui.HomeActivity
import org.onebusaway.android.ui.arrivals.ArrivalDisplayMode
import org.onebusaway.android.ui.arrivals.StopLauncher
import org.onebusaway.android.ui.home.FocusedStop
import org.onebusaway.android.ui.nav.RouteRevealExtras
import org.onebusaway.android.ui.nav.putStopReveal
import org.onebusaway.android.ui.nav.putStopRouteReveal
import org.onebusaway.android.ui.searchresults.SearchResultMode
import org.onebusaway.android.ui.searchresults.searchResultMode
import org.onebusaway.android.ui.tripdetails.TripDetailsLauncher
import org.onebusaway.android.util.DisplayFormat
import org.onebusaway.android.util.GeoPoint

/**
 * `AppWidgetProvider` for the Stop Times widget. Each widget instance is identified by an
 * `appWidgetId` assigned by the system; config and arrival data for each instance are stored in
 * [WidgetPrefs].
 *
 * Renders with classic `RemoteViews`, not Jetpack Glance — Glance still compiles to `RemoteViews`
 * under the hood, so this is a style choice, not a capability one, and it avoids a first-time
 * dependency + pattern integration for this feature.
 */
class StopTimesWidget : AppWidgetProvider() {

    override fun onReceive(context: Context, intent: Intent) {
        handle(context, intent)
        // Whatever that started fetching, stay alive for it.
        WidgetArrivalFetcher.keepAliveWhileFetching(context, ::goAsync)
    }

    private fun handle(context: Context, intent: Intent) {
        val action = intent.action
        super.onReceive(context, intent)
        val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)

        when (action) {
            // The refresh button.
            ACTION_REFRESH_WIDGET -> refreshWidget(context, widgetId)
            // The header of a widget with several stops.
            ACTION_NEXT_STOP -> showNextStop(context, widgetId)
            ACTION_TICK_WIDGET -> {
                scheduleNextTick(context, widgetId)
                tick(context, widgetId)
            }
            ACTION_APPLY_PENDING_CONFIG -> {
                // Callback after requestPinAppWidget succeeds.
                if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
                val config = WidgetPrefs.decodeConfig(intent.getStringExtra(EXTRA_CONFIG)) ?: return

                WidgetPrefs.saveConfig(context, widgetId, config)
                scheduleNextTick(context, widgetId)
                refreshWidget(context, widgetId)
            }
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        Log.d(TAG, "onUpdate widgetIds=${appWidgetIds.toList()}")
        for (appWidgetId in appWidgetIds) {
            scheduleNextTick(context, appWidgetId)
            if (WidgetPrefs.loadConfig(context, appWidgetId) == null) {
                // Widget was placed with no config: on some devices, requestPinAppWidget places the
                // widget without re-launching the configure activity or firing the callback, leaving
                // the pending config unclaimed. Apply it here so the widget is immediately usable
                // without requiring the user to configure it again.
                WidgetPrefs.loadAndClearPendingPinConfig(context)?.let { WidgetPrefs.saveConfig(context, appWidgetId, it) }
            }
            tick(context, appWidgetId)
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        Log.d(TAG, "onDeleted widgetIds=${appWidgetIds.toList()}")
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (appWidgetId in appWidgetIds) {
            alarmManager.cancel(tickIntent(context, appWidgetId))
            WidgetPrefs.delete(context, appWidgetId)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        updateArrivalsFromCache(context, appWidgetId)
    }

    companion object {

        const val ACTION_REFRESH_WIDGET = "org.onebusaway.android.ui.ACTION_REFRESH_WIDGET"
        const val ACTION_NEXT_STOP = "org.onebusaway.android.ui.ACTION_NEXT_WIDGET_STOP"
        const val ACTION_TICK_WIDGET = "org.onebusaway.android.ui.ACTION_TICK_WIDGET"
        const val ACTION_APPLY_PENDING_CONFIG = "org.onebusaway.android.ui.ACTION_APPLY_PENDING_WIDGET_CONFIG"

        /** The pin callback's whole [WidgetConfig], as [WidgetPrefs.encodeConfig] wrote it. */
        const val EXTRA_CONFIG = "widget_config"

        private const val TAG = "StopTimesWidget"

        // The arrivals board's own poll period. A floor, not a promise: the alarm is inexact and
        // non-waking (see scheduleNextTick), so a tick comes up to 45 seconds late, and not at all
        // while the screen is off.
        private val TICK_INTERVAL = 1.minutes

        // Per-widget request-code slots, so no two of a widget's PendingIntents, or two widgets', collide.
        // Each trip's tap needs a slot of its own: PendingIntents that differ only in extras are one.
        private const val REQUEST_SLOT_REFRESH_BUTTON = 0
        private const val REQUEST_SLOT_TICK_ALARM = 1
        private const val REQUEST_SLOT_NEXT_STOP = 2
        private const val REQUEST_SLOT_BODY_TAP = 3
        private const val REQUEST_SLOT_FIRST_TRIP = 4

        // The most trips given a tap of their own in one draw, across the sizes it draws; past it, a pill
        // opens the stop as the widget's body does. A tall route widget at two sizes shows under a hundred.
        private const val MAX_TRIP_TAPS = 128
        private const val REQUEST_CODE_SLOTS = REQUEST_SLOT_FIRST_TRIP + MAX_TRIP_TAPS

        // The header's text, which is what a tap to switch stops lands on.
        private val HEADER_TEXT_IDS = intArrayOf(R.id.stop_times_widget_title, R.id.widget_stop_position, R.id.widget_updated_at)

        /** The cells a widget is first placed at with nothing said, as stop_times_widget_info has them. */
        val DEFAULT_PLACEMENT = PlacementSize(columns = 4, rows = 2)

        /**
         * Sets the size the launcher will first place this widget at, for a pin request about to be
         * made, by switching the provider to the stop_times_widget_info variant for [size] that the
         * manifest lists; the default size is the provider's own info. It is left in place after the pin:
         * a launcher reads it some time after binding the widget, with no moment the app hears of that
         * could safely put it back, and the widget picker offering the size last chosen does no harm.
         * A no-op before Android 12, where a launcher takes no size in cells.
         */
        fun setPlacementSize(context: Context, size: PlacementSize) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
            val variant = if (size == DEFAULT_PLACEMENT) null else "org.onebusaway.android.widget.size.${size.columns}x${size.rows}"
            AppWidgetManager.getInstance(context).updateAppWidgetProviderInfo(ComponentName(context, StopTimesWidget::class.java), variant)
        }

        /**
         * The widget's regular update while the screen is on, and its first on placement. Redraws from
         * the cache at once, which moves the ETAs on and drops departed trips even with no network, then
         * fetches fresh arrivals behind it; [WidgetArrivalFetcher] redraws again when they land. No
         * spinner: this isn't the rider asking. The fetch never replaces one already under way.
         */
        private fun tick(context: Context, appWidgetId: Int) {
            updateArrivalsFromCache(context, appWidgetId)
            if (canFetch(context, appWidgetId)) WidgetArrivalFetcher.fetch(context, appWidgetId, replaceRunning = false)
        }

        /**
         * The refresh the rider asked for, or a new configuration needs: redraws what's cached with the
         * loading spinner in place of the refresh button, and has [WidgetArrivalFetcher] fetch arrivals,
         * starting over if a fetch is already under way. Once it finishes, it calls
         * [updateArrivalsFromCache] to populate the rows.
         */
        fun refreshWidget(context: Context, appWidgetId: Int) {
            val fetching = canFetch(context, appWidgetId)
            updateArrivalsFromCache(context, appWidgetId, loading = fetching)
            if (fetching) WidgetArrivalFetcher.fetch(context, appWidgetId)
        }

        /**
         * Moves a widget with several stops on to its next: drawn at once from that stop's own cache,
         * which is as old as its last showing, with a fetch behind it as [refreshWidget] does.
         */
        private fun showNextStop(context: Context, appWidgetId: Int) {
            val config = WidgetPrefs.loadConfig(context, appWidgetId) ?: return
            if (config.stopCount < 2) return
            WidgetPrefs.saveConfig(context, appWidgetId, config.showingNextStop())
            refreshWidget(context, appWidgetId)
        }

        /** Not for a widget with no configuration, or a paused one, which just shows that state. */
        private fun canFetch(context: Context, appWidgetId: Int): Boolean {
            val config = WidgetPrefs.loadConfig(context, appWidgetId) ?: return false
            return !isPaused(context, config)
        }

        /**
         * Draws the widget from the last cached [WidgetArrivalSnapshot], and only draws: fetching is
         * [tick]'s and [refreshWidget]'s business. Called by them, by [WidgetArrivalFetcher] after a
         * fetch, and on resize. What is drawn at each size is [addArrivalRows]' business.
         *
         * @param loading whether a fetch is on its way, shown as a spinner where the refresh button is.
         */
        fun updateArrivalsFromCache(context: Context, widgetId: Int, loading: Boolean = false) {
            val config = WidgetPrefs.loadConfig(context, widgetId)

            if (config == null) {
                draw(context, widgetId) { size -> frame(context, size, context.getString(R.string.widget_not_configured)) }
                return
            }

            val refreshTap = refreshTap(context, widgetId)
            // With several stops the header switches between them, and says which is showing; with one
            // it is part of the body, and goes where that goes.
            val position = stopPosition(context, config)
            val headerTap = if (position == null) null else broadcastTap(context, widgetId, ACTION_NEXT_STOP, REQUEST_SLOT_NEXT_STOP)

            if (isPaused(context, config)) {
                // The app is on another server than this widget's stop: show why and fetch nothing, since
                // that server would reject the id or answer for a different stop. Tapping opens the app,
                // not the stop's board, which would hit the wrong server too.
                val why = context.getString(R.string.widget_paused_other_region, config.deployment.displayName)
                val appTap = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { activityTap(context, widgetId, it) }
                draw(context, widgetId) { size ->
                    // The reason is the only content, so it takes the rows' place, where it has room to be read.
                    frame(context, size, config.title, position = position, titleBar = config.showTitleBar).also { views ->
                        views.addMessageRow(context, why)
                        appTap?.let { views.setOnClickPendingIntent(R.id.widget_root, it) }
                        (headerTap ?: appTap)?.let { views.setHeaderTap(it) }
                        views.setOnClickPendingIntent(R.id.refresh_header, refreshTap)
                    }
                }
                return
            }

            val snapshot = WidgetPrefs.loadSnapshot(context, widgetId, config)
            val stopTap = activityTap(context, widgetId, stopIntent(context, config, snapshot?.stopPoint))
            val tripTaps = tripTaps(context, widgetId, config, snapshot?.stopPoint, stopTap)

            // Project the server clock forward by elapsed device time since the fetch, instead of
            // comparing a stored fetch time against a fresh System.currentTimeMillis() — the same
            // stale-fallback projection DefaultArrivalsRepository uses, so device clock skew can't leak
            // into these ETAs (#1612).
            //
            // After a reboot there's nothing to project forward from (see sinceFetch), so the arrivals are
            // left out until a fetch lands; a snapshot that is merely old is drawn as it is, as
            // DefaultArrivalsRepository does on a failed refresh, with its age in the header.
            val elapsedSinceFetch = snapshot?.sinceFetch(ElapsedTime.now())

            draw(context, widgetId) { size ->
                val views = if (snapshot == null || elapsedSinceFetch == null) {
                    // Nothing cached yet, or nothing usable: the title alone, no rows.
                    frame(context, size, config.title, loading = loading, position = position, titleBar = config.showTitleBar)
                } else {
                    frame(context, size, config.title, statusLine(context, size, snapshot, elapsedSinceFetch, config.stopNameBesideTitle), loading, position, config.showTitleBar).also {
                        val nowServer = ServerTime(snapshot.serverTimeAtFetchMs) + elapsedSinceFetch
                        addArrivalRows(context, it, config.displayMode, config.times, snapshot, nowServer, size, config.showTitleBar, tripTaps)
                    }
                }
                views.apply {
                    setOnClickPendingIntent(R.id.widget_root, stopTap)
                    setHeaderTap(headerTap ?: stopTap)
                    setOnClickPendingIntent(R.id.refresh_header, refreshTap)
                }
            }
        }

        /**
         * The widget as [updateArrivalsFromCache] would draw it at [size] from [snapshot] as of its fetch,
         * for the setup screen's preview. Nothing in it is tappable.
         *
         * @param stopName the stop's name where the status line is to carry it (see [stopNameBesideTitle]).
         * @param position the stop's place among the widget's, as [stopPosition] gives it.
         */
        internal fun previewViews(
            context: Context,
            title: String,
            stopName: String?,
            position: StopPosition?,
            mode: ArrivalDisplayMode,
            times: WidgetTimes,
            snapshot: WidgetArrivalSnapshot,
            size: WidgetSize,
            titleBar: Boolean
        ): RemoteViews = frame(context, size, title, statusLine(context, size, snapshot, Duration.ZERO, stopName), position = position, titleBar = titleBar).also { views ->
            addArrivalRows(context, views, mode, times, snapshot, ServerTime(snapshot.serverTimeAtFetchMs), size, titleBar)
        }

        /** Which of its stops [config] shows, or null when it has only the one and there is nothing to say. */
        internal fun stopPosition(context: Context, config: WidgetConfig): StopPosition? = if (config.stopCount > 1) StopPosition.of(context, config.position, config.stopCount) else null

        /**
         * Sets what a tap on the header's text does. Always set, since a launcher reapplying an update
         * keeps whatever the last render put there.
         */
        private fun RemoteViews.setHeaderTap(tap: PendingIntent) = HEADER_TEXT_IDS.forEach { setOnClickPendingIntent(it, tap) }

        /**
         * The line under the title: [stopName] when given, else which way the stop faces, and then how
         * long ago its arrivals were fetched. The first part is left out where the line can't hold both
         * (two cells wide, or one cell tall, where it shares the title's row) and when there is neither.
         */
        private fun statusLine(context: Context, size: WidgetSize, snapshot: WidgetArrivalSnapshot, sinceFetch: Duration, stopName: String? = null): String {
            val updated = context.getString(R.string.widget_updated_minutes_ago, sinceFetch.inWholeMinutes)
            if (size.isSingleRow || size.isNarrow) return updated
            val lead = stopName ?: DisplayFormat.stopDirectionText(context, snapshot.stopDirection)
            return if (lead == null) updated else context.getString(R.string.widget_direction_and_updated, lead, updated)
        }

        /**
         * Pushes the widget's views, built by [build] for each size the launcher will show it at. On
         * Android 12+ that is one layout per orientation, and the launcher picks between them itself as
         * the device turns; before that there is one, for the orientation at the time.
         */
        private fun draw(context: Context, widgetId: Int, build: (WidgetSize) -> RemoteViews) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val options = appWidgetManager.getAppWidgetOptions(widgetId)
            val sizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BundleCompat.getParcelableArrayList(options, AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
            } else {
                null
            }
            val views = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !sizes.isNullOrEmpty()) {
                RemoteViews(sizes.associateWith { build(WidgetSize(it.width.toInt(), it.height.toInt())) })
            } else {
                build(sizeNow(context, options))
            }
            appWidgetManager.updateAppWidget(widgetId, views)
        }

        /** The widget's size in the device's current orientation: a launcher reports portrait as min width by max height. */
        private fun sizeNow(context: Context, options: Bundle): WidgetSize = if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            WidgetSize(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH), options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT))
        } else {
            WidgetSize(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH), options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT))
        }

        /**
         * The widget's frame for [size]: its header, with [title], a [status] line and the stop's
         * [position] when the widget has several, over an empty rows container; or with no [titleBar], the
         * container alone. Everything a render can change is set here, since a launcher *reapplies* an update
         * onto the views already showing when the layout is the same: anything left unset keeps whatever
         * the last render gave it rather than falling back to the layout's default.
         */
        private fun frame(context: Context, size: WidgetSize, title: String, status: String = "", loading: Boolean = false, position: StopPosition? = null, titleBar: Boolean = true): RemoteViews {
            val layout = if (size.isSingleRow) R.layout.stop_times_widget_small else R.layout.stop_times_widget
            return RemoteViews(context.packageName, layout).apply {
                removeAllViews(R.id.widget_rows)
                setViewVisibility(R.id.widget_header, if (titleBar) View.VISIBLE else View.GONE)
                setTextViewText(R.id.stop_times_widget_title, title)
                setTextViewText(R.id.widget_updated_at, status)
                setTextViewText(R.id.widget_stop_position, position?.label.orEmpty())
                setContentDescription(R.id.widget_stop_position, position?.description)
                setViewVisibility(R.id.widget_stop_position, if (position == null) View.GONE else View.VISIBLE)
                // One cell wide, the frame's usual side padding would leave the pill too little room for its ETA.
                val res = context.resources
                val sidePx = if (size.isOneCellWide) {
                    res.getDimensionPixelSize(R.dimen.widget_padding_horizontal_tight)
                } else {
                    res.getDimensionPixelSize(R.dimen.widget_padding_horizontal)
                }
                // One cell tall, every dp of height goes to the pills, which carry up to three lines.
                val verticalPx = if (size.isSingleRow) {
                    res.getDimensionPixelSize(R.dimen.widget_padding_vertical_tight)
                } else {
                    res.getDimensionPixelSize(R.dimen.widget_padding_vertical)
                }
                setViewPadding(R.id.widget_root, sidePx, verticalPx, sidePx, verticalPx)
                // One cell wide, or two cells by one: room for the stop's name and the pills, nothing else.
                val bare = size.isOneCellWide || (size.isSingleRow && size.isNarrow)
                setViewVisibility(R.id.widget_updated_at, if (bare) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.widget_refresh_box, if (bare) View.GONE else View.VISIBLE)
                setViewVisibility(R.id.refresh_header, if (loading) View.INVISIBLE else View.VISIBLE)
                setViewVisibility(R.id.widget_loading_spinner, if (loading) View.VISIBLE else View.GONE)
            }
        }

        /**
         * Where a tap on the widget body goes: the configured stop, shown where the rider's "Open
         * stop/route info in" setting says, on the map or as the mapless arrivals board. The setting is
         * read as the widget is drawn, so a change to it reaches the widget on its next tick.
         *
         * @param stopPoint where the stop is, from the last fetch, so the map opens on it at once. Null
         * before the first fetch; the map then takes the location from the stop's arrivals as they load.
         */
        private fun stopIntent(context: Context, config: WidgetConfig, stopPoint: GeoPoint?): Intent = if (PreferencesEntryPoint.get(context).searchResultMode() == SearchResultMode.MAP) {
            Intent(context, HomeActivity::class.java).putStopReveal(FocusedStop(config.stopId, config.stopName, point = stopPoint))
        } else {
            StopLauncher.Builder(context, config.stopId).setStopName(config.stopName).intent
        }

        /** A tap on the widget's body that opens [intent]'s activity: the stop, or the app while paused. */
        private fun activityTap(context: Context, appWidgetId: Int, intent: Intent): PendingIntent = activityTap(context, appWidgetId, REQUEST_SLOT_BODY_TAP, intent)

        private fun activityTap(context: Context, appWidgetId: Int, slot: Int, intent: Intent): PendingIntent = PendingIntent.getActivity(
            context,
            appWidgetId * REQUEST_CODE_SLOTS + slot,
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        /**
         * What a tap on one of the widget's trips opens: what a tap on that trip's ETA pill in the app
         * would, which follows the rider's "Open stop/route info in" setting as [stopIntent] does. On the
         * map, the drawer's: the stop, with the trip's route selected in its direction and its vehicle
         * framed beside the stop. As lists, the board's: the trip's status, scrolled to this stop.
         * A trip the snapshot can't name opens the stop, through [bodyTap].
         *
         * One per draw: each trip takes the next request-code slot, so trips in every size drawn get one.
         */
        private fun tripTaps(context: Context, appWidgetId: Int, config: WidgetConfig, stopPoint: GeoPoint?, bodyTap: PendingIntent): TripTap {
            val onMap = PreferencesEntryPoint.get(context).searchResultMode() == SearchResultMode.MAP
            var taken = 0
            return TripTap { route, arrival ->
                val tripId = arrival.tripId
                val routeId = route.routeId
                if (tripId == null || routeId == null || taken >= MAX_TRIP_TAPS) return@TripTap bodyTap
                val intent = if (onMap) {
                    Intent(context, HomeActivity::class.java).putStopRouteReveal(
                        FocusedStop(config.stopId, config.stopName, point = stopPoint),
                        RouteRevealExtras(routeId, route.shortName, arrival.headsign, focusTripId = tripId, directionId = arrival.directionId)
                    )
                } else {
                    TripDetailsLauncher.Builder(context, tripId)
                        .setStopId(config.stopId)
                        .setScrollMode(TripDetailsLauncher.SCROLL_MODE_STOP)
                        .getIntent()
                }
                activityTap(context, appWidgetId, REQUEST_SLOT_FIRST_TRIP + taken++, intent)
            }
        }

        /**
         * Whether the app is on a different server than [config]'s (see [WidgetDeployment]). Not while the
         * region is still loading: the cached snapshot came from the widget's own server, so keep showing it.
         */
        private fun isPaused(context: Context, config: WidgetConfig): Boolean {
            val current = WidgetEntryPoint.get(context).widgetDeployments().current()
            return current != CurrentServer.Loading && !config.isServedBy(current)
        }

        /** A tap on the refresh button: an immediate fetch (see [refreshWidget]). */
        private fun refreshTap(context: Context, appWidgetId: Int): PendingIntent = broadcastTap(context, appWidgetId, ACTION_REFRESH_WIDGET, REQUEST_SLOT_REFRESH_BUTTON)

        private fun tickIntent(context: Context, appWidgetId: Int): PendingIntent = broadcastTap(context, appWidgetId, ACTION_TICK_WIDGET, REQUEST_SLOT_TICK_ALARM)

        /** A broadcast of [action] back to this provider for one widget, in its own request-code [slot]. */
        private fun broadcastTap(context: Context, appWidgetId: Int, action: String, slot: Int): PendingIntent = PendingIntent.getBroadcast(
            context,
            appWidgetId * REQUEST_CODE_SLOTS + slot,
            Intent(context, StopTimesWidget::class.java).setAction(action).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        /**
         * Schedules this widget's next [tick], replacing any already pending. Inexact and non-waking on
         * purpose: a sleeping phone isn't woken for a widget nobody can see, and a tick that came due
         * with the screen off fires as it comes back on, so the widget catches up as the rider looks.
         */
        private fun scheduleNextTick(context: Context, appWidgetId: Int) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.set(AlarmManager.ELAPSED_REALTIME, (ElapsedTime.now() + TICK_INTERVAL).ms, tickIntent(context, appWidgetId))
        }
    }
}

/** Which of a widget's stops is showing: the header's [label] ("2/3"), and what a screen reader says of it. */
internal data class StopPosition(val label: String, val description: String) {
    companion object {
        /** For the stop at [index], from 0, of [count]. */
        fun of(context: Context, index: Int, count: Int) = StopPosition(
            context.getString(R.string.widget_stop_position, index + 1, count),
            context.getString(R.string.widget_stop_position_description, index + 1, count)
        )
    }
}

/** A widget's size on the home screen in cells, each from 1: [columns] up to 4 and [rows] up to 3. */
data class PlacementSize(val columns: Int, val rows: Int)
