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

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.launch
import org.onebusaway.android.R
import org.onebusaway.android.api.data.StopArrivals
import org.onebusaway.android.api.data.StopArrivalsDataSource
import org.onebusaway.android.preferences.PreferencesRepository
import org.onebusaway.android.time.ElapsedTime
import org.onebusaway.android.time.ServerTime
import org.onebusaway.android.ui.arrivals.ArrivalDisplayMode
import org.onebusaway.android.ui.arrivals.DefaultArrivalsRepository
import org.onebusaway.android.ui.arrivals.arrivalDisplayDefault
import org.onebusaway.android.ui.arrivals.components.ArrivalDisplayModeSwitch
import org.onebusaway.android.ui.compose.components.CheckboxRow
import org.onebusaway.android.ui.compose.components.ObaTopAppBar
import org.onebusaway.android.ui.compose.components.rememberRouteBadgeColors
import org.onebusaway.android.ui.compose.theme.ObaTheme
import org.onebusaway.android.util.ROUTE_NAME_ORDER
import org.onebusaway.android.util.getRouteDisplayName

/** A route the stop offers. [color] is the agency's own colour for it, null when it publishes none. */
private data class RouteOption(val id: String, val shortName: String, val color: Int?)

/**
 * One of the widget's stops as the setup screen holds it.
 *
 * @param selectedIds the routes chosen for it. Null for a stop with no choice made yet, which takes
 * every route it offers once they load: the widget shows as many as fit, so the whole stop is the
 * natural start and deselecting is the edit.
 * @param savedRouteNames the id -> short name map it was last saved with. A stop whose routes fail to
 * load keeps its saved ones through an unrelated save by these, instead of dropping out of the widget.
 */
private data class StopDraft(
    val stopId: String,
    val stopName: String,
    val selectedIds: Set<String>? = null,
    val savedRouteNames: Map<String, String> = emptyMap()
) {
    /** As saved, naming each chosen route by what [offer] calls it now, else by what it was saved as. */
    fun toWidgetStop(offer: StopOffer?): WidgetStop {
        val fetched = offer?.routes.orEmpty().associate { it.id to it.shortName }
        return WidgetStop(stopId, stopName, selectedIds.orEmpty().associateWith { fetched[it] ?: savedRouteNames[it] ?: it })
    }
}

private fun WidgetStop.toDraft() = StopDraft(stopId, stopName, routeShortNames.keys.takeIf { it.isNotEmpty() }, routeShortNames)

/** What a stop offers the setup screen: its [routes] to pick from, and its current [arrivals] for the preview (null if the fetch failed). */
private class StopOffer(val routes: List<RouteOption>, val arrivals: StopArrivals?)

// The preview's cell grid: a likeness of a launcher's, whose real cells vary by device.
private val PREVIEW_CELL_HEIGHT = 108.dp
private val PREVIEW_CELL_GAP = 8.dp
private const val PREVIEW_GRID_COLUMNS = 4
private val PREVIEW_COLUMNS = 1..PREVIEW_GRID_COLUMNS
private val PREVIEW_ROWS = 1..3

// A preview is drawn as of its fetch and never projected forward, so when it was received is unused.
private val PREVIEW_RECEIVED_AT = ElapsedTime(0L)

// How far the "add to home screen" dialog insets its preview from the screen's sides, near enough.
private val PIN_PREVIEW_SIDE_MARGIN = 32.dp

/** The length of [cells] of the preview's grid, each [cell] long, with the gaps between them. */
private fun previewSpan(cells: Int, cell: Dp): Dp = cell * cells + PREVIEW_CELL_GAP * (cells - 1)

// The route grid's cells: at least this wide, so a name like "D Line" fits, and as many columns as that allows.
private val ROUTE_CELL_MIN_WIDTH = 60.dp
private val ROUTE_CELL_HEIGHT = 36.dp
private val ROUTE_CELL_GAP = 6.dp

// A resize handle: the dot drawn on the preview's edge, and the larger strip around it that takes the drag.
private val PREVIEW_HANDLE_DOT = 14.dp
private val PREVIEW_HANDLE_TOUCH = 32.dp

/**
 * Configures a single Stop Times widget instance: pick a stop (via [StopPickerActivity]), pick which
 * of its routes to list (all of them to start with), and name the widget; then, if wanted, add more
 * stops for it to switch between. Saving either updates an existing
 * instance's [WidgetConfig] (reconfigure flow) or, when launched pre-placement with no `appWidgetId`
 * yet, requests the system pin a new one ([pinWidgetWithConfig]).
 */
@AndroidEntryPoint
class StopTimesWidgetConfigActivity : ComponentActivity() {

    @Inject
    lateinit var stopArrivalsDataSource: StopArrivalsDataSource

    @Inject
    lateinit var widgetDeployments: WidgetDeployments

    @Inject
    lateinit var preferences: PreferencesRepository

    private var appWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED) // The widget is not added unless the user hits Save.

        appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)

        // Opened from a stop's own page: that stop, to start with.
        val stopId = intent.getStringExtra(EXTRA_STOP_ID)
        val stopName = intent.getStringExtra(EXTRA_STOP_NAME).orEmpty()
        var stops = listOfNotNull(stopId?.let { StopDraft(it, stopName) })
        var editing = 0
        var widgetName = ""

        // A new widget starts on the app's own arrival display; an existing one keeps what it was given.
        var displayMode = preferences.arrivalDisplayDefault()
        var times = WidgetTimes()
        var showTitleBar = true

        // If editing an existing widget (opened via its "reconfigure" affordance, with no stop extras
        // of its own), load the saved config to pre-populate the fields — unless it's for another server:
        // this screen saves to the current one, so it starts blank rather than rebind the old stop ids.
        if (stopId == null && appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            val current = widgetDeployments.current()
            WidgetPrefs.loadConfig(this, appWidgetId)?.takeIf { current == CurrentServer.Loading || it.isServedBy(current) }?.let { existing ->
                stops = existing.stops.map { it.toDraft() }
                editing = existing.position
                widgetName = existing.widgetName
                displayMode = existing.displayMode
                times = existing.times.orDefault()
                showTitleBar = existing.showTitleBar
            }
        }

        setContent {
            ObaTheme {
                StopTimesWidgetConfigScreen(
                    initialStops = stops,
                    initialEditing = editing,
                    initialWidgetName = widgetName,
                    initialDisplayMode = displayMode,
                    initialTimes = times,
                    initialShowTitleBar = showTitleBar,
                    loadRoutes = ::loadRoutesForStop,
                    onSave = ::onSave,
                    onCancel = ::finish
                )
            }
        }
    }

    // Built from the stop's own route metadata + the response's reference pool, not the arrivals list
    // itself — a stop with no arrival in the fetch window (off-hours for a weekend/holiday-only route,
    // or a stale stop whose service was later restructured) would otherwise offer no routes to pick.
    private suspend fun loadRoutesForStop(stopId: String): StopOffer {
        val response = stopArrivalsDataSource.arrivals(stopId, DefaultArrivalsRepository.MINUTES_AFTER_MAX).getOrNull()
        val routeIds = response?.stop?.routeIds.orEmpty()
        val routes = routeIds
            .mapNotNull { id -> response?.route(id)?.let { RouteOption(id, getRouteDisplayName(it).ifEmpty { id }, it.color) } }
            .sortedWith(compareBy(ROUTE_NAME_ORDER) { it.shortName })
        return StopOffer(routes, response)
    }

    /**
     * Saves the widget as [widgetName] with [stops], showing the one at [shown].
     *
     * @param arrivals that stop's arrivals as the screen has them, null if their fetch failed.
     * @param showTitleBar whether the widget has its header.
     * @param size the size the preview was left at, which a new widget is placed at.
     */
    private fun onSave(stops: List<WidgetStop>, shown: Int, widgetName: String, displayMode: ArrivalDisplayMode, times: WidgetTimes, showTitleBar: Boolean, arrivals: StopArrivals?, size: PlacementSize) {
        // Bind the widget to the server its stop was picked from (see WidgetDeployment).
        val deployment = (widgetDeployments.current() as? CurrentServer.On)?.deployment
        if (deployment == null) {
            Toast.makeText(this, R.string.widget_config_no_region, Toast.LENGTH_SHORT).show()
            return
        }
        val config = WidgetConfig.of(stops, shown, widgetName, deployment, displayMode.value, times, showTitleBar)

        if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            pinWidgetWithConfig(config, arrivals, size)
            return
        }

        WidgetPrefs.saveConfig(this, appWidgetId, config)
        StopTimesWidget.refreshWidget(this, appWidgetId)

        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId))
        finish()
    }

    private fun pinWidgetWithConfig(config: WidgetConfig, arrivals: StopArrivals?, size: PlacementSize) {
        val appWidgetManager = AppWidgetManager.getInstance(this)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !appWidgetManager.isRequestPinAppWidgetSupported) {
            Toast.makeText(this, R.string.widget_config_add_manually, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Save the config before requesting the pin. On some Android versions the system launches the
        // configure activity after placement anyway, which we don't want; StopTimesWidget.onUpdate
        // detects and silently applies this instead of showing the config screen again.
        WidgetPrefs.savePendingPinConfig(this, config)

        val callbackIntent = Intent(this, StopTimesWidget::class.java).apply {
            action = StopTimesWidget.ACTION_APPLY_PENDING_CONFIG
            putExtra(StopTimesWidget.EXTRA_CONFIG, WidgetPrefs.encodeConfig(config))
        }

        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            flags = flags or PendingIntent.FLAG_MUTABLE // required so the system can inject EXTRA_APPWIDGET_ID
        }
        // A random (not fixed) request code: two concurrent pin flows (e.g. the user backs out of one and
        // starts another before the first is placed) must not resolve to the same underlying
        // PendingIntent, which — since FLAG_UPDATE_CURRENT keeps the object but replaces its extras —
        // would let the second flow's config silently overwrite the first's callback before it fires.
        val requestCode = Random.nextInt()
        val callbackPendingIntent = PendingIntent.getBroadcast(this, requestCode, callbackIntent, flags)

        val previewExtras = Bundle().apply { putParcelable(AppWidgetManager.EXTRA_APPWIDGET_PREVIEW, pinPreview(config, arrivals, size)) }

        // The request carries no size of its own: the launcher places the widget at the provider's.
        StopTimesWidget.setPlacementSize(this, size)

        appWidgetManager.requestPinAppWidget(ComponentName(this, StopTimesWidget::class.java), previewExtras, callbackPendingIntent)
        finish()
    }

    /**
     * What the system's "add to home screen" dialog shows: the widget itself, drawn by its own code from
     * the stop's [arrivals] as the setup screen's preview is. Without them, the widget picker's sample
     * under this widget's title.
     */
    private fun pinPreview(config: WidgetConfig, arrivals: StopArrivals?, placement: PlacementSize): RemoteViews {
        if (arrivals == null) {
            return RemoteViews(packageName, R.layout.stop_times_widget_preview).apply {
                setTextViewText(R.id.preview_stop_name, config.title)
                config.routeShortNames.values.firstOrNull()?.let { setTextViewText(R.id.widget_route_1_title, it) }
            }
        }
        // The placement in the setup preview's likeness of a launcher's cells. It only chooses the
        // layout; the dialog sizes the views.
        val cellWidth = (resources.configuration.screenWidthDp.dp - PIN_PREVIEW_SIDE_MARGIN * 2 - PREVIEW_CELL_GAP * (PREVIEW_GRID_COLUMNS - 1)) / PREVIEW_GRID_COLUMNS
        val size = WidgetSize(
            previewSpan(placement.columns, cellWidth).value.toInt(),
            previewSpan(placement.rows, PREVIEW_CELL_HEIGHT).value.toInt()
        )
        return StopTimesWidget.previewViews(
            context = this,
            title = config.title,
            stopName = config.stopNameBesideTitle,
            position = StopTimesWidget.stopPosition(this, config),
            mode = config.displayMode,
            times = config.times,
            snapshot = buildWidgetSnapshot(config.stopId, config.routeShortNames, arrivals, PREVIEW_RECEIVED_AT),
            size = size,
            titleBar = config.showTitleBar
        )
    }

    companion object {
        const val EXTRA_STOP_ID = "stop_id"
        const val EXTRA_STOP_NAME = "stop_name"

        /** An intent that opens the widget setup with [stopId] already chosen and [stopName] as its title. */
        fun newIntent(context: Context, stopId: String, stopName: String): Intent = Intent(context, StopTimesWidgetConfigActivity::class.java)
            .putExtra(EXTRA_STOP_ID, stopId)
            .putExtra(EXTRA_STOP_NAME, stopName)
    }
}

@Composable
private fun StopTimesWidgetConfigScreen(
    initialStops: List<StopDraft>,
    initialEditing: Int,
    initialWidgetName: String,
    initialDisplayMode: ArrivalDisplayMode,
    initialTimes: WidgetTimes,
    initialShowTitleBar: Boolean,
    loadRoutes: suspend (String) -> StopOffer,
    onSave: (stops: List<WidgetStop>, shown: Int, widgetName: String, displayMode: ArrivalDisplayMode, times: WidgetTimes, showTitleBar: Boolean, arrivals: StopArrivals?, size: PlacementSize) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current

    var stops by remember { mutableStateOf(initialStops) }
    // The stop the fields below edit and the preview shows, and the one the widget shows once saved.
    var editing by remember { mutableIntStateOf(initialEditing) }
    // What each stop offers, by stop id, once fetched.
    val offers = remember { mutableStateMapOf<String, StopOffer>() }
    // The widget's own name, whichever stop it shows. Blank, each stop shows under its own.
    var widgetName by remember { mutableStateOf(initialWidgetName) }
    var displayMode by remember { mutableStateOf(initialDisplayMode) }
    var times by remember { mutableStateOf(initialTimes) }
    var showTitleBar by remember { mutableStateOf(initialShowTitleBar) }
    var showMoreOptions by rememberSaveable { mutableStateOf(false) }
    // The preview's size in cells, which is the size a new widget is placed at.
    var previewColumns by rememberSaveable { mutableIntStateOf(StopTimesWidget.DEFAULT_PLACEMENT.columns) }
    var previewRows by rememberSaveable { mutableIntStateOf(StopTimesWidget.DEFAULT_PLACEMENT.rows) }

    val stop = stops.getOrNull(editing)
    fun edit(change: (StopDraft) -> StopDraft) {
        stops = stops.mapIndexed { index, draft -> if (index == editing) change(draft) else draft }
    }

    val pickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode != Activity.RESULT_OK || data == null) {
            // Backing out of the picker with no stop leaves nothing to set up.
            if (stops.isEmpty()) onCancel()
            return@rememberLauncherForActivityResult
        }
        val pickedId = data.getStringExtra(StopPickerActivity.EXTRA_STOP_ID) ?: return@rememberLauncherForActivityResult
        val pickedName = data.getStringExtra(StopPickerActivity.EXTRA_STOP_NAME).orEmpty()
        // A stop is in the widget once: picking one it already has goes to that one.
        val existing = stops.indexOfFirst { it.stopId == pickedId }
        if (existing >= 0) {
            editing = existing
        } else {
            stops = stops + StopDraft(pickedId, pickedName)
            editing = stops.lastIndex
        }
    }
    val pickStop = { pickerLauncher.launch(Intent(context, StopPickerActivity::class.java)) }

    // Opened with no stop (added from the home screen's widget list): choosing one is the first step, so
    // go straight to the picker. rememberSaveable, so a recreated activity doesn't open a second picker
    // over the first.
    var pickerOpened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (stops.isEmpty() && !pickerOpened) {
            pickerOpened = true
            pickStop()
        }
    }

    val stopIds = stops.map { it.stopId }
    LaunchedEffect(stopIds) {
        stopIds.filter { it !in offers }.forEach { id ->
            launch {
                val offer = loadRoutes(id)
                offers[id] = offer
                val all = offer.routes.mapTo(mutableSetOf()) { it.id }
                stops = stops.map { if (it.stopId == id && it.selectedIds == null) it.copy(selectedIds = all) else it }
            }
        }
    }

    val offer = stop?.let { offers[it.stopId] }
    val routes = offer?.routes.orEmpty()
    val selectedRouteIds = stop?.selectedIds.orEmpty()

    Scaffold(topBar = { ObaTopAppBar(title = stringResource(R.string.widget_config_title), onBack = onCancel) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                StopTabs(
                    titles = stops.map { it.stopName },
                    selected = editing,
                    onSelect = { editing = it },
                    onAdd = pickStop,
                    onRemove = {
                        stops = stops.filterIndexed { index, _ -> index != editing }
                        editing = editing.coerceAtMost(stops.lastIndex)
                    }
                )

                OutlinedTextField(
                    value = widgetName,
                    onValueChange = { widgetName = it },
                    label = { Text(stringResource(R.string.widget_config_widget_name)) },
                    placeholder = { Text(stop?.stopName.orEmpty()) },
                    supportingText = { Text(stringResource(R.string.widget_config_widget_name_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.widget_config_selected_routes),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { edit { it.copy(selectedIds = routes.mapTo(mutableSetOf()) { route -> route.id }) } }, enabled = routes.isNotEmpty()) {
                        Text(stringResource(R.string.widget_config_select_all))
                    }
                    TextButton(onClick = { edit { it.copy(selectedIds = emptySet()) } }, enabled = selectedRouteIds.isNotEmpty()) {
                        Text(stringResource(R.string.widget_config_select_none))
                    }
                }

                if (stop != null && offer == null) {
                    CircularProgressIndicator()
                } else {
                    RouteGrid(
                        routes = routes,
                        selectedIds = selectedRouteIds,
                        onToggle = { id -> edit { it.copy(selectedIds = if (id in selectedRouteIds) selectedRouteIds - id else selectedRouteIds + id) } }
                    )
                }

                // The board's own Time / Route switch, so the widget's choice reads as the same setting.
                ArrivalDisplayModeSwitch(
                    mode = displayMode,
                    onChange = { displayMode = it },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(0.dp)
                )

                TextButton(onClick = { showMoreOptions = !showMoreOptions }, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(if (showMoreOptions) R.string.widget_config_fewer_options else R.string.widget_config_more_options))
                }
                if (showMoreOptions) {
                    Column {
                        CheckboxRow(
                            stringResource(R.string.widget_config_show_title_bar),
                            showTitleBar,
                            { showTitleBar = it },
                            Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        )
                        TimesOptions(times, onChange = { times = it })
                    }
                }

                val stopArrivals = offer?.arrivals
                if (stop != null && stopArrivals != null && selectedRouteIds.isNotEmpty()) {
                    val shown = stop.toWidgetStop(offer)
                    val name = widgetName.trim()
                    WidgetPreview(
                        title = name.ifEmpty { shown.stopName },
                        stopName = shown.stopName.takeIf { stops.size > 1 && name.isNotEmpty() },
                        position = if (stops.size > 1) StopPosition.of(context, editing, stops.size) else null,
                        stopId = shown.stopId,
                        selectedRoutes = shown.routeShortNames,
                        displayMode = displayMode,
                        times = times,
                        titleBar = showTitleBar,
                        arrivals = stopArrivals,
                        columns = previewColumns,
                        rows = previewRows,
                        onResize = { columns, rows ->
                            previewColumns = columns
                            previewRows = rows
                        }
                    )
                }
            }

            Button(
                onClick = {
                    val saved = stops.map { it.toWidgetStop(offers[it.stopId]) }
                    val missingRoutes = saved.indexOfFirst { it.routeShortNames.isEmpty() }
                    if (missingRoutes >= 0) {
                        // Go to the stop that needs it, which may not be the one in view.
                        editing = missingRoutes
                        Toast.makeText(context, R.string.widget_config_select_at_least_one_route, Toast.LENGTH_SHORT).show()
                        return@Button
                    }
                    onSave(saved, editing, widgetName.trim(), displayMode, times, showTitleBar, offers[saved[editing].stopId]?.arrivals, PlacementSize(previewColumns, previewRows))
                },
                enabled = stops.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.widget_config_save_widget))
            }
        }
    }
}

/**
 * The widget's stops by name, with the one being edited picked out, and the way
 * to add another. With more than one there is also the way to drop the one in view, and a line on how
 * the widget moves between them.
 */
@Composable
private fun StopTabs(titles: List<String>, selected: Int, onSelect: (Int) -> Unit, onAdd: () -> Unit, onRemove: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.widget_config_stops), style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            titles.forEachIndexed { index, title ->
                FilterChip(selected = index == selected, onClick = { onSelect(index) }, label = { Text(title, maxLines = 1) })
            }
            AssistChip(onClick = onAdd, label = { Text(stringResource(R.string.widget_config_add_stop)) })
        }
        if (titles.size > 1) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.widget_config_switch_stops_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onRemove) { Text(stringResource(R.string.widget_config_remove_stop)) }
            }
        }
    }
}

/**
 * Which of a trip's times the widget prints. The ETA or the live time has to show, so whichever is the
 * last one checked can't be unchecked. The scheduled time is a detail of the live time, indented under it
 * and available only while that is on.
 */
@Composable
private fun TimesOptions(times: WidgetTimes, onChange: (WidgetTimes) -> Unit) {
    val row = Modifier.fillMaxWidth().padding(vertical = 4.dp)
    Column {
        CheckboxRow(stringResource(R.string.widget_config_show_eta), times.eta, { onChange(times.copy(eta = it)) }, row, enabled = times.live)
        CheckboxRow(stringResource(R.string.widget_config_show_live_time), times.live, { onChange(times.copy(live = it)) }, row, enabled = times.eta)
        CheckboxRow(
            stringResource(R.string.widget_config_show_scheduled_time),
            checked = times.scheduled && times.live,
            onCheckedChange = { onChange(times.copy(scheduled = it)) },
            modifier = row.padding(start = 36.dp),
            enabled = times.live
        )
    }
}

/**
 * The stop's routes as a grid of equal cells, as many columns as fit. Selection is shown by fill alone,
 * in the route's own colour as the board's badge has it, with no check mark, so choosing a route never
 * changes a cell's size or moves its neighbours.
 */
@Composable
private fun RouteGrid(routes: List<RouteOption>, selectedIds: Set<String>, onToggle: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = ((maxWidth + ROUTE_CELL_GAP) / (ROUTE_CELL_MIN_WIDTH + ROUTE_CELL_GAP)).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(ROUTE_CELL_GAP)) {
            routes.chunked(columns).forEach { rowRoutes ->
                Row(horizontalArrangement = Arrangement.spacedBy(ROUTE_CELL_GAP)) {
                    rowRoutes.forEach { route ->
                        val selected = route.id in selectedIds
                        // The board's badge colours: the route's own, or the neutral chip when it has none.
                        val (badgeFill, badgeInk) = rememberRouteBadgeColors(route.color)
                        Surface(
                            checked = selected,
                            onCheckedChange = { onToggle(route.id) },
                            modifier = Modifier.weight(1f).height(ROUTE_CELL_HEIGHT),
                            shape = MaterialTheme.shapes.small,
                            color = if (selected) badgeFill else Color.Transparent,
                            contentColor = if (selected) badgeInk else MaterialTheme.colorScheme.onSurfaceVariant,
                            border = if (selected) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    route.shortName,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }
                        }
                    }
                    // A short last row keeps its cells the same width as the rows above.
                    repeat(columns - rowRoutes.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/**
 * The widget as it will look, drawn by the widget's own code ([StopTimesWidget.previewViews]) from the
 * stop's current [arrivals], so the preview can't drift from the real thing. Dragging the handle on its
 * right or bottom edge resizes it, following the finger and settling on whole cells when let go, as a
 * launcher's resize does. Cell sizes are a likeness: a launcher's real cell varies by device.
 */
@Composable
private fun WidgetPreview(
    title: String,
    stopName: String?,
    position: StopPosition?,
    stopId: String,
    selectedRoutes: Map<String, String>,
    displayMode: ArrivalDisplayMode,
    times: WidgetTimes,
    titleBar: Boolean,
    arrivals: StopArrivals,
    columns: Int,
    rows: Int,
    onResize: (columns: Int, rows: Int) -> Unit
) {
    // Non-null only mid-drag, when the edge follows the finger instead of sitting on a cell boundary.
    var draggedWidth by remember { mutableStateOf<Dp?>(null) }
    var draggedHeight by remember { mutableStateOf<Dp?>(null) }
    val density = LocalDensity.current
    val context = LocalContext.current

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.widget_config_preview), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(R.string.widget_config_preview_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Half a handle hangs past each dragged edge, so the widest widget leaves room for it.
            val cellWidth = (maxWidth - PREVIEW_HANDLE_TOUCH / 2 - PREVIEW_CELL_GAP * (PREVIEW_GRID_COLUMNS - 1)) / PREVIEW_GRID_COLUMNS
            fun cellsIn(length: Dp, cell: Dp) = ((length + PREVIEW_CELL_GAP) / (cell + PREVIEW_CELL_GAP)).roundToInt()
            val widths = previewSpan(PREVIEW_COLUMNS.first, cellWidth)..previewSpan(PREVIEW_COLUMNS.last, cellWidth)
            val heights = previewSpan(PREVIEW_ROWS.first, PREVIEW_CELL_HEIGHT)..previewSpan(PREVIEW_ROWS.last, PREVIEW_CELL_HEIGHT)
            val width = draggedWidth ?: previewSpan(columns, cellWidth)
            val height = draggedHeight ?: previewSpan(rows, PREVIEW_CELL_HEIGHT)

            val snapshot = remember(stopId, selectedRoutes, arrivals) { buildWidgetSnapshot(stopId, selectedRoutes, arrivals, PREVIEW_RECEIVED_AT) }
            // Drawn at the whole cells the edges would settle on, so a drag only rebuilds the widget as it
            // crosses into another cell; in between, the views already showing stretch with the frame.
            val settledSize = WidgetSize(
                previewSpan(cellsIn(width, cellWidth).coerceIn(PREVIEW_COLUMNS), cellWidth).value.toInt(),
                previewSpan(cellsIn(height, PREVIEW_CELL_HEIGHT).coerceIn(PREVIEW_ROWS), PREVIEW_CELL_HEIGHT).value.toInt()
            )
            val views = remember(title, stopName, position, displayMode, times, snapshot, settledSize, titleBar) {
                StopTimesWidget.previewViews(context, title, stopName, position, displayMode, times, snapshot, settledSize, titleBar)
            }

            Box(Modifier.size(width + PREVIEW_HANDLE_TOUCH / 2, height + PREVIEW_HANDLE_TOUCH / 2)) {
                AndroidView(
                    factory = { FrameLayout(it) },
                    update = { container ->
                        if (container.tag !== views) {
                            container.tag = views
                            container.removeAllViews()
                            container.addView(views.apply(container.context, container))
                        }
                    },
                    modifier = Modifier.size(width, height)
                )
                ResizeHandle(
                    orientation = Orientation.Horizontal,
                    onDrag = { delta -> draggedWidth = (width + with(density) { delta.toDp() }).coerceIn(widths) },
                    onRelease = {
                        onResize(cellsIn(width, cellWidth).coerceIn(PREVIEW_COLUMNS), rows)
                        draggedWidth = null
                    },
                    modifier = Modifier.align(Alignment.TopEnd).size(PREVIEW_HANDLE_TOUCH, height)
                )
                ResizeHandle(
                    orientation = Orientation.Vertical,
                    onDrag = { delta -> draggedHeight = (height + with(density) { delta.toDp() }).coerceIn(heights) },
                    onRelease = {
                        onResize(columns, cellsIn(height, PREVIEW_CELL_HEIGHT).coerceIn(PREVIEW_ROWS))
                        draggedHeight = null
                    },
                    modifier = Modifier.align(Alignment.BottomStart).size(width, PREVIEW_HANDLE_TOUCH)
                )
            }
        }
    }
}

/** A dot on one of the preview's edges that drags along [orientation] to move that edge. */
@Composable
private fun ResizeHandle(orientation: Orientation, onDrag: (deltaPx: Float) -> Unit, onRelease: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.draggable(
            state = rememberDraggableState(onDrag),
            orientation = orientation,
            onDragStopped = { onRelease() }
        ),
        contentAlignment = Alignment.Center
    ) {
        Box(Modifier.size(PREVIEW_HANDLE_DOT).background(MaterialTheme.colorScheme.primary, CircleShape))
    }
}
