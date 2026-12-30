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
package org.onebusaway.android.ui.mylists

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.onebusaway.android.R
import org.onebusaway.android.ui.compose.ListUiState
import org.onebusaway.android.ui.compose.components.CenteredLongPressMenu
import org.onebusaway.android.ui.compose.components.LineBadge
import org.onebusaway.android.ui.compose.components.LoadingContent
import org.onebusaway.android.ui.compose.components.StopNameText
import org.onebusaway.android.ui.compose.theme.ObaTheme

/** A labelled action in a row's overflow (⋮) menu. */
data class RowAction(val label: String, val onClick: () -> Unit)

/**
 * The body of a My-tab list (it lives inside the tab activity's toolbar, so there's no [Scaffold]):
 * a centered spinner while loading, the [itemContent] rows, or [emptyText] centered when a load
 * returns nothing. Content-provider reads don't surface errors to the user, so [ListUiState.Error]
 * also falls back to [emptyText].
 */
@Composable
fun <T> MyListContent(
    state: ListUiState<T>,
    emptyText: String,
    itemKey: (T) -> Any,
    itemContent: @Composable (T) -> Unit
) {
    // A Surface so descendants inherit onSurface as their content color (without it, text with no
    // explicit color falls back to the LocalContentColor default of black — invisible on a dark list).
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize()) {
            when (state) {
                ListUiState.Loading -> LoadingContent(Modifier.align(Alignment.Center))

                is ListUiState.Success -> if (state.items.isEmpty()) {
                    EmptyText(emptyText)
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        items(state.items, key = itemKey) { item ->
                            itemContent(item)
                            HorizontalDivider()
                        }
                    }
                }

                ListUiState.Error -> EmptyText(emptyText)
            }
        }
    }
}

@Composable
private fun BoxScope.EmptyText(text: String) {
    Text(
        text = text,
        modifier = Modifier.align(Alignment.Center).padding(24.dp),
        textAlign = TextAlign.Center,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

/**
 * A stop row: a leading favorite star (when also starred), the bold name over its long-form
 * direction. Matching the legacy list, there's no visible overflow button — the per-item [actions]
 * are reached via a long-press context menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StopRow(
    item: StopListItem,
    onClick: () -> Unit,
    actions: List<RowAction>,
    // Long-pressing an arrival badge starts or stops that bus's live countdown (#2166). Null on the
    // lists that show no badges (recents), where there is nothing to long-press.
    onToggleTracking: ((ArrivalBadge) -> Unit)? = null
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = if (actions.isEmpty()) null else ({ expanded = true })
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FavoriteStarSlot(item.isFavorite)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                StopNameText(
                    item.name,
                    isCustomName = item.isCustomName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                item.directionText?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                ArrivalsRow(item.arrivals, onToggleTracking, onClick)
            }
        }
        RowActionsMenu(expanded, actions) { expanded = false }
    }
}

/** The starred-stops live arrivals: a spinner while loading, then badges or a note if the filter
 *  leaves no arrivals. Null means this list doesn't show arrivals (e.g. recents). [onStopClick] is
 *  the enclosing row's tap, which a trackable badge has to re-offer (see [ArrivalBadgeChip]). */
@Composable
private fun ArrivalsRow(
    arrivals: StopArrivals?,
    onToggleTracking: ((ArrivalBadge) -> Unit)?,
    onStopClick: () -> Unit
) {
    when (arrivals) {
        null -> {}
        StopArrivals.Loading -> CircularProgressIndicator(
            modifier = Modifier.padding(top = 6.dp).size(16.dp),
            strokeWidth = 2.dp
        )
        is StopArrivals.Loaded -> if (arrivals.badges.isNotEmpty()) {
            Row(
                Modifier
                    .padding(top = 6.dp)
                    .horizontalScroll(rememberScrollState())
            ) {
                arrivals.badges.forEach { badge ->
                    ArrivalBadgeChip(badge, onToggleTracking, onStopClick)
                }
            }
        } else if (arrivals.hiddenRouteCount > 0) {
            val count = arrivals.hiddenRouteCount
            Text(
                text = stringResource(
                    R.string.starred_stop_no_visible_arrivals,
                    pluralStringResource(R.plurals.stop_info_hidden_routes, count, count)
                ),
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/**
 * One arrival badge, with the Track long-press menu when the badge names a trip that can be followed
 * (#2166). The row's own long press is the stop menu, so the badge stops the gesture from reaching it
 * — a long press *on a bus* is about that bus. Its *tap* is still the row's, but has to be re-offered
 * as [onStopClick] rather than left to bubble: `combinedClickable` is a terminal gesture handler, so
 * once the badge takes the long press it consumes the tap too, and a mis-hit would do nothing.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ArrivalBadgeChip(
    badge: ArrivalBadge,
    onToggleTracking: ((ArrivalBadge) -> Unit)?,
    onStopClick: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    // Non-null only when this badge names a trip *and* the host offers the action; capturing it as one
    // nullable lambda keeps the two conditions from having to be re-checked at every use below.
    val onTrack: (() -> Unit)? = if (badge.trackable != null && onToggleTracking != null) {
        { onToggleTracking(badge) }
    } else {
        null
    }
    Box {
        Surface(
            shape = RoundedCornerShape(4.dp),
            color = colorResource(badge.colorRes),
            modifier = Modifier
                .padding(end = 6.dp)
                .then(
                    if (onTrack != null) {
                        Modifier.combinedClickable(
                            // Only the long press is the badge's own; a tap does what the row does, so
                            // a mis-hit still opens the stop.
                            onClick = onStopClick,
                            onLongClick = { expanded = true }
                        )
                    } else {
                        Modifier
                    }
                )
        ) {
            Text(
                badge.text,
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        if (onTrack != null) {
            val label = stringResource(
                if (badge.tracked) {
                    R.string.bus_options_menu_untrack_route
                } else {
                    R.string.bus_options_menu_track_route
                }
            )
            RowActionsMenu(expanded, listOf(RowAction(label, onTrack))) { expanded = false }
        }
    }
}

/**
 * A route row: the center-justified route-number badge on the left (its text shrinks to fit longer
 * short names), the long name beside it. Like the legacy list there's no overflow button — the
 * per-item [actions] are reached via a long-press context menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RouteRow(item: RouteListItem, onClick: () -> Unit, actions: List<RowAction>) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = if (actions.isEmpty()) null else ({ expanded = true })
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LineBadge(item.shortName)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                item.longName?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            }
        }
        RowActionsMenu(expanded, actions) { expanded = false }
    }
}

/**
 * A saved-reminder row: the trip name over its route · headsign and the "Departs at …" time. Like the
 * other My-tab rows the per-item [actions] (edit / delete / show stop / show route) are a long-press menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReminderRow(item: ReminderItem, onClick: () -> Unit, actions: List<RowAction>) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = if (actions.isEmpty()) null else ({ expanded = true })
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_drawer_alarm),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
                val subtitle = listOfNotNull(item.routeText, item.headsign).joinToString("  ·  ")
                if (subtitle.isNotEmpty()) {
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(item.departureText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        RowActionsMenu(expanded, actions) { expanded = false }
    }
}

/** A fixed-width leading slot holding the favorite star (or empty), so row content stays aligned. */
@Composable
private fun FavoriteStarSlot(favorite: Boolean) {
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        if (favorite) {
            Icon(
                painter = painterResource(R.drawable.star),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                modifier = Modifier.size(23.dp)
            )
        }
    }
}

/** The centered list of [actions], shared by the stop, route, and reminder long-press menus. */
@Composable
private fun RowActionsMenu(expanded: Boolean, actions: List<RowAction>, onDismiss: () -> Unit) {
    CenteredLongPressMenu(expanded = expanded, onDismissRequest = onDismiss) {
        actions.forEach { action ->
            DropdownMenuItem(
                text = { Text(action.label) },
                onClick = {
                    onDismiss()
                    action.onClick()
                }
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Preview — a few route rows showing the badge: a short number, the two-line "G Line", a long name.

@Preview(showBackground = true)
@Composable
private fun RouteRowPreview() {
    ObaTheme {
        // Mirror the real host: rows live inside MyListContent's Surface, which sets the content color.
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column {
                listOf(
                    RouteListItem("1", "G Line", "G-Line Rapid Ride", null),
                    RouteListItem("2", "12", "Interlaken Park Via 19th Ave", null),
                    RouteListItem("3", "8", "S to S Evt Frwy Station - N to Everett Station", "http://x"),
                    RouteListItem("4", "225", "Sheridan Park", null)
                ).forEachIndexed { index, item ->
                    if (index > 0) HorizontalDivider()
                    RouteRow(item, onClick = {}, actions = emptyList())
                }
            }
        }
    }
}
