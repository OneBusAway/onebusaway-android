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

import android.app.PendingIntent
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.IdRes
import androidx.annotation.LayoutRes
import kotlin.math.abs
import kotlin.time.Duration
import kotlinx.serialization.Serializable
import org.onebusaway.android.R
import org.onebusaway.android.time.ServerTime
import org.onebusaway.android.time.etaMinutes
import org.onebusaway.android.ui.arrivals.ArrivalDisplayMode
import org.onebusaway.android.ui.arrivals.components.ArrivalClock
import org.onebusaway.android.ui.arrivals.components.clockOf
import org.onebusaway.android.util.ArrivalInfoUtils
import org.onebusaway.android.util.DisplayFormat
import org.onebusaway.android.util.ScheduleDeviation
import org.onebusaway.android.util.routeBadgeChipColor
import org.onebusaway.android.util.routeBadgeChipTextColor

/**
 * Which of a trip's times the widget prints: the [eta] in minutes, and the [live] clock time it is now
 * expected at. [scheduled] is subordinate to [live]: it adds the timetable time where a prediction moved
 * the trip off it, struck through beside the live one, as on the board, and means nothing without it.
 */
@Serializable
data class WidgetTimes(val eta: Boolean = true, val live: Boolean = true, val scheduled: Boolean = true) {

    /** At least one of [eta] and [live] has to show, so a choice of neither reads as the default. */
    fun orDefault(): WidgetTimes = if (eta || live) this else WidgetTimes()
}

/** A widget's size on screen, in dp, as the launcher reports it. */
internal data class WidgetSize(val widthDp: Int, val heightDp: Int) {

    /** One home-screen cell tall: the frame's single-line header, and a single row beneath it. */
    val isSingleRow: Boolean get() = heightDp <= SINGLE_ROW_MAX_HEIGHT_DP

    /** Two cells wide: a route row has room for one pill, and a time row for its badge and ETA alone. */
    val isNarrow: Boolean get() = widthDp < WIDE_MIN_WIDTH_DP

    /** One cell wide: room for a single pill, if the frame's side padding gives way. */
    val isOneCellWide: Boolean get() = widthDp < TWO_CELLS_MIN_WIDTH_DP
}

/** The row layouts the widget is built from. Which one a size gets is [widgetLayout]'s decision. */
internal enum class WidgetRowStyle(@param:LayoutRes val rowLayout: Int) {
    ROUTE_LINE(R.layout.widget_row_route_line),
    ROUTE_TALL(R.layout.widget_row_route_tall),
    STRIP(R.layout.widget_row_strip),
    STACK(R.layout.widget_pill_badged_stacked),
    TIME_FULL(R.layout.widget_row_time_full),
    TIME_COMPACT(R.layout.widget_row_time_compact),
    TIME_NARROW(R.layout.widget_row_time_narrow)
}

/** How a widget of some size lays out its arrivals: which row, and how many of them. */
internal data class WidgetLayout(val style: WidgetRowStyle, val rows: Int)

// Layout arithmetic, in dp. These restate what the layouts under res/layout/widget_row_*.xml and
// stop_times_widget*.xml need at the default font scale; rows share the leftover height equally, so a
// larger font squeezes rows before it clips them.
private const val SINGLE_ROW_MAX_HEIGHT_DP = 110
private const val WIDE_MIN_WIDTH_DP = 250
private const val TWO_CELLS_MIN_WIDTH_DP = 120
private const val VERTICAL_PADDING_DP = 24
private const val HEADER_STACKED_DP = 36
private const val ROW_TIME_FULL_DP = 56
private const val ROW_SHORT_DP = 44

/** The row height from which a route row takes its taller badge and pills: widget_eta_height_tall and breathing room. */
private const val ROW_ROUTE_TALL_DP = 62

/**
 * A one-cell-wide widget's header is its title alone. Each stacked pill needs its route chip, ETA and
 * two clock lines plus its margins, which has to come to one pill per cell: a Pixel reports two cells
 * as 198dp tall, leaving two pills 77dp each.
 */
private const val HEADER_TITLE_ONLY_DP = 20
private const val STACKED_PILL_DP = 72

/** The most departures the time display lists; the widget doesn't scroll. */
private const val MAX_TIME_ROWS = 6

/** The time display keeps its full board row only when at least this many fit; fewer reads as a waste of a tall widget. */
private const val MIN_FULL_TIME_ROWS = 4

/** The most pills a route row offers, before the row's width trims them further. */
private const val MAX_PILLS_PER_ROUTE = 4

/**
 * The narrowest a badged pill in the one-row strip can be, margins included, and still hold "12min"
 * under its route chip. Two of them have to fit a two-cell widget, which is about 150dp inside its padding.
 */
private const val STRIP_PILL_MIN_WIDTH_DP = 64
private const val MAX_STRIP_PILLS = 4

/**
 * The least height at which a one-cell-tall pill holds its route chip, ETA and two clock lines: the
 * frame's tight padding and one-line header, plus those four lines at the default font scale.
 */
private const val STRIP_CORRECTED_MIN_HEIGHT_DP = 96

/**
 * The layout for [mode] at [size], for a widget configured with [routeCount] routes.
 *
 * One cell tall, both displays are the same strip: the next departures across routes, as many pills as
 * the width holds, down to the single next arrival at one cell wide. The display only comes into play
 * with a second row, and only from two cells wide: a one-cell-wide widget stacks the same pills instead,
 * about one per cell. Route display: one line per route, its badge and pills. Time display: the
 * board's time-order row while enough of them fit, then a shorter row. No row names where its trip is
 * headed, which costs more width than a widget has; the header says which way the stop faces instead.
 *
 * @param titleBar whether the frame has its header, whose height the rows otherwise get.
 */
internal fun widgetLayout(mode: ArrivalDisplayMode, size: WidgetSize, routeCount: Int, titleBar: Boolean = true): WidgetLayout {
    if (size.isSingleRow) return WidgetLayout(WidgetRowStyle.STRIP, 1)
    if (size.isOneCellWide) {
        val pills = (size.heightDp - VERTICAL_PADDING_DP - (if (titleBar) HEADER_TITLE_ONLY_DP else 0)) / STACKED_PILL_DP
        return WidgetLayout(WidgetRowStyle.STACK, pills.coerceIn(1, MAX_STRIP_PILLS))
    }
    fun rowsThatFit(rowDp: Int) = (size.heightDp - VERTICAL_PADDING_DP - (if (titleBar) HEADER_STACKED_DP else 0)) / rowDp
    val shortRows = rowsThatFit(ROW_SHORT_DP).coerceAtLeast(1)
    val routes = routeCount.coerceAtLeast(1)
    return when (mode) {
        ArrivalDisplayMode.ROUTE -> {
            // Fewer routes than the height could list leaves each row more of it, which bigger pills use.
            val rows = minOf(routes, shortRows)
            WidgetLayout(if (rowsThatFit(ROW_ROUTE_TALL_DP) >= rows) WidgetRowStyle.ROUTE_TALL else WidgetRowStyle.ROUTE_LINE, rows)
        }
        ArrivalDisplayMode.TIME -> when {
            size.isNarrow -> WidgetLayout(WidgetRowStyle.TIME_NARROW, shortRows.coerceAtMost(MAX_TIME_ROWS))
            rowsThatFit(ROW_TIME_FULL_DP) >= MIN_FULL_TIME_ROWS ->
                WidgetLayout(WidgetRowStyle.TIME_FULL, rowsThatFit(ROW_TIME_FULL_DP).coerceAtMost(MAX_TIME_ROWS))
            else -> WidgetLayout(WidgetRowStyle.TIME_COMPACT, shortRows.coerceAtMost(MAX_TIME_ROWS))
        }
    }
}

/**
 * Fills [frame]'s rows container with [snapshot]'s arrivals as of [now], laid out for [size].
 *
 * ETAs are minutes from [now] with the clock time beside them, as on the arrivals board. The minutes
 * are only as fresh as the last redraw, which nothing guarantees on time; the clock time is what stays
 * right in between.
 */
internal fun addArrivalRows(
    context: Context,
    frame: RemoteViews,
    mode: ArrivalDisplayMode,
    times: WidgetTimes,
    snapshot: WidgetArrivalSnapshot,
    now: ServerTime,
    size: WidgetSize,
    titleBar: Boolean = true,
    tripTap: TripTap? = null
) {
    // Departures since the fetch can reorder routes, so sort again: soonest first, empty routes last.
    val routes = snapshot.routes
        .map { route -> route.copy(arrivals = route.arrivals.filter { it.isShownAt(now) }) }
        .sortedBy { it.arrivals.firstOrNull()?.displayTimeMs ?: Long.MAX_VALUE }
    val layout = widgetLayout(mode, size, routes.size, titleBar)
    val rows = RowBinder(context, now, size, times.orDefault(), noArrivalsText(context, snapshot.clearFor(now)), titleBar, tripTap)
    when (layout.style) {
        WidgetRowStyle.STRIP -> rows.addStrip(frame, routes)
        WidgetRowStyle.STACK -> rows.addStack(frame, layout, routes)
        WidgetRowStyle.ROUTE_LINE, WidgetRowStyle.ROUTE_TALL -> rows.addRouteRows(frame, layout, routes)
        WidgetRowStyle.TIME_FULL, WidgetRowStyle.TIME_COMPACT, WidgetRowStyle.TIME_NARROW -> rows.addTimeRows(frame, layout, routes)
    }
}

/**
 * What stands in for arrivals that aren't there: how long the stop or route is [clearFor], in whole
 * hours once that's an hour or more, or just that there are none when the fetch's window isn't known.
 */
private fun noArrivalsText(context: Context, clearFor: Duration?): String {
    if (clearFor == null) return context.getString(R.string.widget_no_upcoming_arrivals)
    val hours = clearFor.inWholeHours.toInt()
    return if (hours == 0) {
        context.getString(R.string.widget_no_arrivals_within_minutes, clearFor.inWholeMinutes.coerceAtLeast(1))
    } else {
        context.resources.getQuantityString(R.plurals.widget_no_arrivals_within_hours, hours, hours)
    }
}

/**
 * Adds [child] as the [position]th view under [parentId], whose earlier children the caller has removed
 * with `removeAllViews`.
 *
 * On Android 12+ the child is given its position as a stable id, so a launcher applying this update
 * over the last one keeps the view already in that position and updates it in place. A plain `addView`
 * has it inflate a new one every time, which shows as the pills blinking on each refresh. Either way a
 * child has to set everything it can change, since the view it lands on may have shown something else.
 */
internal fun RemoteViews.addChild(@IdRes parentId: Int, child: RemoteViews, position: Int) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) addStableView(parentId, child, position) else addView(parentId, child)
}

/** What a tap on one trip's pill or row opens, for the widget on the home screen; a preview has none. */
internal fun interface TripTap {
    fun forTrip(route: WidgetArrivalSnapshot.Route, arrival: WidgetArrivalSnapshot.Arrival): PendingIntent
}

/** Puts [text] in place of the rows, for when there is nothing to list. */
internal fun RemoteViews.addMessageRow(context: Context, text: String) {
    val message = RemoteViews(context.packageName, R.layout.widget_row_message)
    message.setTextViewText(R.id.widget_row_message, text)
    addChild(R.id.widget_rows, message, position = 0)
}

private typealias Route = WidgetArrivalSnapshot.Route
private typealias Arrival = WidgetArrivalSnapshot.Arrival

private class RowBinder(
    private val context: Context,
    private val now: ServerTime,
    private val size: WidgetSize,
    private val times: WidgetTimes,
    private val noArrivalsText: String,
    private val titleBar: Boolean,
    private val tripTap: TripTap?
) {

    private val res = context.resources
    private val pkg = context.packageName
    private val density = res.displayMetrics.density
    private val isDark = res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val font = res.getString(R.string.widget_font_family)
    private val etaNumberPx = res.getDimensionPixelSize(R.dimen.widget_eta_number_text_size)

    fun addRouteRows(frame: RemoteViews, layout: WidgetLayout, routes: List<Route>) {
        val shown = routes.take(layout.rows)
        // A tall row's pills have the height for the struck timetable time as well.
        val tall = layout.style == WidgetRowStyle.ROUTE_TALL
        val pillLayout = if (tall) R.layout.widget_pill_tall else R.layout.widget_pill
        val pillTexts = shown.map { route -> route.arrivals.take(MAX_PILLS_PER_ROUTE).map { pillText(it, etaNumberPx, maxClockLines = if (tall) 2 else 1) } }
        val columns = pillColumns(pillTexts)

        shown.forEachIndexed { index, route ->
            val row = RemoteViews(pkg, layout.style.rowLayout)
            bindBadge(row, route)
            row.removeAllViews(R.id.widget_row_pills)
            // A route with nothing upcoming keeps its row, which says so in place of pills.
            val empty = route.arrivals.isEmpty()
            row.setViewVisibility(R.id.widget_row_pills, if (empty) View.GONE else View.VISIBLE)
            row.setViewVisibility(R.id.widget_row_empty, if (empty) View.VISIBLE else View.GONE)
            row.setTextViewText(R.id.widget_row_empty, noArrivalsText)
            route.arrivals.take(columns).forEachIndexed { column, arrival ->
                row.addChild(R.id.widget_row_pills, pill(pillLayout, route, arrival, pillTexts[index][column]), column)
            }
            bindDivider(row, index)
            frame.addChild(R.id.widget_rows, row, index)
        }
    }

    /**
     * One cell tall: the next departures across every route, each pill naming its route. As many as the
     * width holds; at one cell wide, just the next arrival.
     */
    fun addStrip(frame: RemoteViews, routes: List<Route>) {
        val departures = departuresInTimeOrder(routes)
        if (departures.isEmpty()) return addMessage(frame)
        val fitting = ((size.widthDp - 2 * dp(R.dimen.widget_padding_horizontal)) / STRIP_PILL_MIN_WIDTH_DP).toInt()
        val strip = RemoteViews(pkg, WidgetRowStyle.STRIP.rowLayout)
        // The struck timetable time is a third line, shown only where a one-cell-tall pill has the height.
        val clockLines = if (size.heightDp >= STRIP_CORRECTED_MIN_HEIGHT_DP) 2 else 1
        strip.removeAllViews(R.id.widget_row_pills)
        val slots = fitting.coerceIn(1, MAX_STRIP_PILLS)
        departures.take(slots).forEachIndexed { index, departure ->
            strip.addChild(R.id.widget_row_pills, badgedPill(R.layout.widget_pill_badged, departure, clockLines), index)
        }
        holdSlots(strip, R.id.widget_row_pills, R.layout.widget_pill_badged, from = departures.size, until = slots)
        frame.addChild(R.id.widget_rows, strip, position = 0)
    }

    /** One cell wide and taller than one: the strip's pills, stacked. */
    fun addStack(frame: RemoteViews, layout: WidgetLayout, routes: List<Route>) {
        val departures = departuresInTimeOrder(routes)
        if (departures.isEmpty()) return addMessage(frame)
        departures.take(layout.rows).forEachIndexed { index, departure ->
            frame.addChild(R.id.widget_rows, badgedPill(layout.style.rowLayout, departure, maxClockLines = 2), index)
        }
        holdSlots(frame, R.id.widget_rows, layout.style.rowLayout, from = departures.size, until = layout.rows)
    }

    /**
     * Fills the slots [from] up to [until] under [parentId] with blank pills of [layoutRes]. The pills
     * share their row or column by weight, so with fewer departures than slots the ones there would
     * grow to fill it; holding the empty slots keeps each pill to its one slot, about a cell.
     */
    private fun holdSlots(parent: RemoteViews, @IdRes parentId: Int, @LayoutRes layoutRes: Int, from: Int, until: Int) {
        for (position in from until until) {
            parent.addChild(parentId, RemoteViews(pkg, layoutRes).apply { setViewVisibility(R.id.widget_pill, View.INVISIBLE) }, position)
        }
    }

    private fun badgedPill(@LayoutRes layoutRes: Int, departure: Pair<Route, Arrival>, maxClockLines: Int): RemoteViews {
        val (route, arrival) = departure
        return pill(layoutRes, route, arrival, pillText(arrival, etaNumberPx, maxClockLines)).apply {
            setTextViewText(R.id.widget_pill_badge, route.shortName)
            // The chip takes the route's colour as a row's badge does; with none, it stays white on the pill.
            val (fill, ink) = routeChipColors(route) ?: (Color.WHITE to Color.BLACK)
            setInt(R.id.widget_pill_badge_bg, "setColorFilter", fill)
            setTextColor(R.id.widget_pill_badge, ink)
            // A strikethrough is inaudible, so a corrected time is spoken as the board speaks it.
            val corrected = arrival.struckTime().takeIf { maxClockLines >= 2 }
            if (corrected != null && !arrival.isCanceled) {
                setContentDescription(
                    R.id.widget_pill_text,
                    context.getString(R.string.stop_info_clock_corrected, corrected, arrival.clock().expected)
                )
            }
        }
    }

    /** The trip's clock time and any timetable time it corrects, by the board's own rule ([clockOf]). */
    private fun Arrival.clock(): ArrivalClock {
        val expected = ServerTime(displayTimeMs)
        return clockOf(context, expected, ServerTime(scheduledTimeMs).takeIf { it != expected })
    }

    /** The instant of the clock time this widget prints for the trip, if it prints one. */
    private fun Arrival.shownClockMs(): Long? = displayTimeMs.takeIf { times.live }

    /** The timetable time to strike through: only when a prediction moved the trip and both times are wanted. */
    private fun Arrival.struckTime(): String? = if (times.live && times.scheduled) clock().corrects else null

    fun addTimeRows(frame: RemoteViews, layout: WidgetLayout, routes: List<Route>) {
        val departures = departuresInTimeOrder(routes).take(layout.rows)
        if (departures.isEmpty()) return addMessage(frame)
        val numberPx = res.getDimensionPixelSize(R.dimen.widget_time_eta_text_size)
        departures.forEachIndexed { index, (route, arrival) ->
            val status = arrival.status
            val color = context.getColor(status.displayColorRes)
            // The clock beside the ETA. With the ETA switched off the clock *is* the big figure, so
            // only a struck timetable time is left to go beside it.
            val shownClock = arrival.shownClockMs()?.let { DisplayFormat.formatTime(context, it) }
            val sideClock = shownClock.takeIf { times.eta }
            val struck = arrival.struckTime()
            val statusLabel = statusLabel(arrival)
            val row = RemoteViews(pkg, layout.style.rowLayout)
            bindBadge(row, route)
            row.setTextViewText(R.id.widget_row_status, statusLabel)
            row.setInt(R.id.widget_row_status, "setBackgroundResource", status.fillDrawable)
            row.setTextViewText(
                R.id.widget_row_detail,
                sideClock?.let { context.getString(R.string.widget_time_detail, it, statusLabel) } ?: statusLabel
            )
            row.setTextViewText(R.id.widget_row_clock, sideBySide(struck, sideClock))
            row.setTextViewText(R.id.widget_row_eta, pillText(arrival, numberPx, maxClockLines = 0))
            row.setTextColor(R.id.widget_row_eta, color)
            row.setInt(R.id.widget_row_realtime, "setColorFilter", color)
            row.setViewVisibility(R.id.widget_row_realtime, if (arrival.isLive) View.VISIBLE else View.INVISIBLE)
            row.setContentDescription(R.id.widget_row_eta, if (arrival.isCanceled) canceledDescription(shownClock.orEmpty()) else null)
            // A time row is one trip, so the whole row is its pill.
            tripTap?.let { row.setOnClickPendingIntent(R.id.widget_row, it.forTrip(route, arrival)) }
            bindDivider(row, index)
            frame.addChild(R.id.widget_rows, row, index)
        }
    }

    /** The rule over the [index]th row divides it from what is above, which for the first is the title bar if any. */
    private fun bindDivider(row: RemoteViews, index: Int) {
        row.setViewVisibility(R.id.widget_row_divider, if (index == 0 && !titleBar) View.GONE else View.VISIBLE)
    }

    private fun addMessage(frame: RemoteViews) = frame.addMessageRow(context, noArrivalsText)

    private fun departuresInTimeOrder(routes: List<Route>): List<Pair<Route, Arrival>> = routes
        .flatMap { route -> route.arrivals.map { route to it } }
        .sortedBy { (_, arrival) -> arrival.displayTimeMs }

    /**
     * How many pills every shown route row has room for. Measured, not assumed: an ETA's width varies
     * with its digits, the locale's clock format and the 12/24-hour setting.
     */
    private fun pillColumns(pillTexts: List<List<CharSequence>>): Int {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            // The widget's pinned font, not the launcher's, which may be wider and clip the last pill.
            typeface = Typeface.create(font, Typeface.NORMAL)
            textSize = res.getDimension(R.dimen.widget_eta_small_text_size)
        }
        val rowWidthDp = size.widthDp - 2 * dp(R.dimen.widget_padding_horizontal) - dp(R.dimen.widget_badge_width) - dp(R.dimen.widget_badge_gap)
        return pillColumnsThatFit(
            rowWidthPx = rowWidthDp * density,
            rows = pillTexts,
            // getDesiredWidth, not measureText: it measures the size spans and takes the wider line.
            measurePx = { text -> Layout.getDesiredWidth(text, paint) },
            pillPaddingPx = 2 * res.getDimension(R.dimen.widget_eta_padding_horizontal),
            pillMinWidthPx = res.getDimension(R.dimen.widget_eta_min_width),
            gapPx = res.getDimension(R.dimen.widget_eta_gap)
        )
    }

    private fun dp(dimenRes: Int): Float = res.getDimension(dimenRes) / density

    private fun pill(@LayoutRes layoutRes: Int, route: Route, arrival: Arrival, text: CharSequence): RemoteViews = RemoteViews(pkg, layoutRes).apply {
        // Shown again where the view it lands on last held an empty slot (see holdSlots).
        setViewVisibility(R.id.widget_pill, View.VISIBLE)
        tripTap?.let { setOnClickPendingIntent(R.id.widget_pill, it.forTrip(route, arrival)) }
        setTextViewText(R.id.widget_pill_text, text)
        setInt(R.id.widget_pill, "setBackgroundResource", arrival.status.fillDrawable)
        setViewVisibility(R.id.widget_pill_realtime, if (arrival.isLive) View.VISIBLE else View.GONE)
        // Screen readers don't announce the strike, hence the description. Cleared otherwise: the view
        // may be one that last showed a canceled trip (see addChild).
        setContentDescription(R.id.widget_pill_text, if (arrival.isCanceled) canceledDescription(text.toString()) else null)
    }

    private fun canceledDescription(text: String) = context.getString(R.string.widget_eta_canceled_description, text)

    /** The board's one-line corrected pair: the struck timetable time, then the time in force. Either may be absent. */
    private fun sideBySide(struck: String?, inForce: String?): CharSequence {
        val text = SpannableStringBuilder()
        if (struck != null) {
            text.append(struck)
            text.setSpan(StrikethroughSpan(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (struck != null && inForce != null) text.append("  ")
        if (inForce != null) text.append(inForce)
        return text
    }

    /**
     * A trip's times as the widget's [times] choice has them, largest first.
     *
     * The big figure is the ETA as the board writes it — the minutes bold with their unit small
     * ("4min"), or "NOW" — or, with the ETA switched off, the clock time, its AM/PM small. Up to
     * [maxClockLines] small lines join it: the clock time in force, and the timetable time a prediction
     * moved it from, struck through, as the board's pill does. Where both don't fit the struck one goes
     * first. A canceled trip is struck through entirely.
     */
    private fun pillText(arrival: Arrival, numberPx: Int, maxClockLines: Int): CharSequence {
        val text = SpannableStringBuilder()
        fun styled(part: String, vararg spans: Any) {
            val start = text.length
            text.append(part)
            for (span in spans) text.setSpan(span, start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        fun emphasized(part: String, sizePx: Int) = styled(part, AbsoluteSizeSpan(sizePx), StyleSpan(Typeface.BOLD))
        fun line() {
            if (text.isNotEmpty()) text.append('\n')
        }
        fun struckLine(time: String) {
            line()
            styled(time, StrikethroughSpan(), ForegroundColorSpan(CORRECTED_TIME_COLOR))
        }

        val shownClockMs = arrival.shownClockMs()
        val struck = arrival.struckTime()
        if (times.eta || shownClockMs == null) {
            val minutes = etaMinutes(ServerTime(arrival.displayTimeMs), now)
            if (minutes == 0L) {
                emphasized(context.getString(R.string.stop_info_eta_now), (numberPx * WORD_SIZE_RATIO).toInt())
            } else {
                for (part in DisplayFormat.formatEtaParts(context, minutes)) {
                    if (part.emphasized) emphasized(part.text, numberPx) else text.append(part.text)
                }
            }
            if (shownClockMs != null && maxClockLines >= 1) {
                if (struck != null && maxClockLines >= 2) struckLine(struck)
                line()
                text.append(DisplayFormat.formatTime(context, shownClockMs))
            }
        } else {
            // No ETA: the clock time is the figure, with the time it corrects above it.
            if (struck != null && maxClockLines >= 1) struckLine(struck)
            line()
            for (part in DisplayFormat.formatTimeParts(context, shownClockMs)) {
                if (part.emphasized) emphasized(part.text, (numberPx * WORD_SIZE_RATIO).toInt()) else text.append(part.text)
            }
        }
        if (arrival.isCanceled) text.setSpan(StrikethroughSpan(), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return text
    }

    /** The words beside a departure in the time display: the board's own, from the same deviation. */
    private fun statusLabel(arrival: Arrival): String = when {
        arrival.isCanceled -> context.getString(R.string.stop_info_canceled)
        arrival.status == ScheduleDeviation.Status.SCHEDULED -> context.getString(R.string.stop_info_scheduled)
        else -> ArrivalInfoUtils.computeArrivalLabel(res, arrival.status, abs(ScheduleDeviation.roundedMinutes(arrival.deviation)))
    }

    /**
     * The route's short name on a chip in the route's colour, through the board's own badge tones
     * ([routeBadgeChipColor]); a route with no usable colour takes a neutral chip.
     */
    private fun bindBadge(row: RemoteViews, route: Route) {
        val (fill, ink) = routeChipColors(route)
            ?: (context.getColor(R.color.md_theme_surfaceContainerHighest) to context.getColor(R.color.md_theme_onSurface))
        row.setInt(R.id.widget_badge_bg, "setColorFilter", fill)
        row.setTextColor(R.id.widget_badge_text, ink)
        row.setTextViewText(R.id.widget_badge_text, route.shortName)
        row.setTextViewTextSize(R.id.widget_badge_text, TypedValue.COMPLEX_UNIT_PX, badgeTextSizePx(route.shortName))
    }

    /**
     * The route's own colour as a chip fill and the ink on it, through the board's badge tones, or null
     * for a route with no usable colour. Both tones come from the same source, so they are null together.
     */
    private fun routeChipColors(route: Route): Pair<Int, Int>? {
        val fill = routeBadgeChipColor(route.color, isDark) ?: return null
        val ink = routeBadgeChipTextColor(route.color, isDark) ?: return null
        return fill to ink
    }

    /**
     * The largest size, stepping down 10% at a time as the board's badge does, at which [name] fits the
     * badge on one line; a name too long even at the floor is left to clip.
     */
    private fun badgeTextSizePx(name: String): Float {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(font, Typeface.BOLD) }
        val roomPx = res.getDimension(R.dimen.widget_badge_width) - 2 * BADGE_TEXT_INSET_DP * density
        var sizePx = res.getDimension(R.dimen.widget_badge_text_size)
        val floorPx = sizePx * BADGE_TEXT_MIN_RATIO
        while (sizePx > floorPx) {
            paint.textSize = sizePx
            if (paint.measureText(name) <= roomPx) break
            sizePx *= BADGE_TEXT_STEP
        }
        return sizePx
    }

    private companion object {
        /** "NOW" and a clock time are set a little under the minutes' size, as the board sets "NOW", so a word doesn't outgrow a number. */
        const val WORD_SIZE_RATIO = 0.8f

        /** The struck timetable time, on a pill's white text: fainter, as the board draws the superseded one of the two. */
        val CORRECTED_TIME_COLOR = Color.argb(0xBF, 0xFF, 0xFF, 0xFF)
        const val BADGE_TEXT_INSET_DP = 4
        const val BADGE_TEXT_STEP = 0.9f
        const val BADGE_TEXT_MIN_RATIO = 0.55f
    }
}

/** Tracked in real time and still running: what earns the real-time glyph. */
private val WidgetArrivalSnapshot.Arrival.isLive: Boolean get() = isPredicted && !isCanceled

/**
 * The pill fill for a schedule-deviation state: the app's one source of truth for that colour (#2043),
 * as a drawable because a widget's rounded fill can't be tinted on every API level.
 */
private val ScheduleDeviation.Status.fillDrawable: Int
    get() = when (this) {
        ScheduleDeviation.Status.EARLY -> R.drawable.widget_eta_bg_early
        ScheduleDeviation.Status.DELAYED -> R.drawable.widget_eta_bg_late
        ScheduleDeviation.Status.ON_TIME -> R.drawable.widget_eta_bg_on_time
        ScheduleDeviation.Status.SCHEDULED -> R.drawable.widget_eta_bg_scheduled
    }

/**
 * How many ETA columns fit every row in [rowWidthPx] (after padding and the badge); at
 * least 1. Pill sizing mirrors layout/widget_pill.xml via the same dimens. Rows with fewer pills don't
 * limit the others.
 */
internal fun pillColumnsThatFit(
    rowWidthPx: Float,
    rows: List<List<CharSequence>>,
    measurePx: (CharSequence) -> Float,
    pillPaddingPx: Float,
    pillMinWidthPx: Float,
    gapPx: Float
): Int {
    val maxColumns = rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
    val fitting = rows.minOfOrNull { texts ->
        var used = 0f
        var fit = 0
        for ((i, text) in texts.withIndex()) {
            used += (if (i > 0) gapPx else 0f) + maxOf(measurePx(text) + pillPaddingPx, pillMinWidthPx)
            if (used > rowWidthPx) break
            fit++
        }
        if (fit == texts.size) Int.MAX_VALUE else fit
    } ?: Int.MAX_VALUE
    return fitting.coerceIn(1, maxColumns)
}
