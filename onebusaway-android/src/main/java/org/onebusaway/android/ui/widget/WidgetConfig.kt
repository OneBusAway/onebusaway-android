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

import kotlinx.serialization.Serializable
import org.onebusaway.android.ui.arrivals.ArrivalDisplayMode

/**
 * The user's configuration for a single Stop Times widget instance. Persisted (as JSON, via
 * [WidgetPrefs]) keyed by the widget's `appWidgetId`.
 *
 * A widget can hold several stops and shows one at a time; a tap on its header moves to the next. The
 * stop it shows is spelled out in [stopId], [stopName] and [routeShortNames], and the
 * rest wait in [otherStops] in the order they come up, so [showingNextStop] is a rotation. Build one
 * from the rider's list with [of].
 *
 * @param widgetName the rider's name for the widget, whichever stop it shows. Empty when they gave
 * none, and the header is then titled by the stop showing; read it through [title].
 * @param deployment the server every stop here belongs to; the widget pauses while the app is on another.
 * @param routeShortNames route id -> short name (e.g. "1_100" -> "44"), for the routes the widget
 * lists; a size too small for all of them shows the soonest.
 * @param arrivalDisplay the [ArrivalDisplayMode.value] this widget lists arrivals in; read it through
 * [displayMode]. Null on a config saved before the choice existed.
 * @param times which of a trip's times this widget prints.
 * @param otherStops the stops not showing, next first. Empty for a widget with one stop.
 * @param showTitleBar whether the widget has its header: the title, how old the arrivals are, and
 * the refresh button. Without it the arrivals take the whole widget, and there is no header to tap
 * to refresh or to move to the next stop.
 * @param position where the shown stop sits in the rider's own order ([stops]), from 0.
 */
@Serializable
data class WidgetConfig(
    val stopId: String,
    val stopName: String,
    val widgetName: String,
    val deployment: WidgetDeployment,
    val routeShortNames: Map<String, String> = emptyMap(),
    val arrivalDisplay: String? = null,
    val times: WidgetTimes = WidgetTimes(),
    val otherStops: List<WidgetStop> = emptyList(),
    val position: Int = 0,
    val showTitleBar: Boolean = true
) {
    /** Grouped by route or in time order, as the arrivals board's own setting. */
    val displayMode: ArrivalDisplayMode get() = ArrivalDisplayMode.fromPreference(arrivalDisplay)

    /** The header's title: the widget's own name, or with none the name of the stop it shows. */
    val title: String get() = widgetName.ifEmpty { stopName }

    /**
     * The stop's name for the line under the title, which carries it when the title can't: a widget of
     * several stops with a name of its own would otherwise not say which stop is showing.
     */
    val stopNameBesideTitle: String? get() = stopName.takeIf { stopCount > 1 && widgetName.isNotEmpty() }

    val stopCount: Int get() = 1 + otherStops.size

    /** Every stop, in the order the rider gave them. The shown one is at [position]. */
    val stops: List<WidgetStop>
        get() = otherStops.takeLast(position) + WidgetStop(stopId, stopName, routeShortNames) + otherStops.dropLast(position)

    /** This widget showing the stop after the current one, back to the first after the last. */
    fun showingNextStop(): WidgetConfig = of(stops, (position + 1) % stopCount, widgetName, deployment, arrivalDisplay, times, showTitleBar)

    companion object {

        /** A widget named [widgetName] holding [stops], which must not be empty, showing the one at [shown]. */
        fun of(stops: List<WidgetStop>, shown: Int, widgetName: String, deployment: WidgetDeployment, arrivalDisplay: String?, times: WidgetTimes, showTitleBar: Boolean = true): WidgetConfig {
            val stop = stops[shown]
            return WidgetConfig(
                stopId = stop.stopId,
                stopName = stop.stopName,
                widgetName = widgetName,
                deployment = deployment,
                routeShortNames = stop.routeShortNames,
                arrivalDisplay = arrivalDisplay,
                times = times,
                otherStops = stops.drop(shown + 1) + stops.take(shown),
                position = shown,
                showTitleBar = showTitleBar
            )
        }
    }
}

/** One of a widget's stops: its id and name, and the routes listed for it. */
@Serializable
data class WidgetStop(
    val stopId: String,
    val stopName: String,
    val routeShortNames: Map<String, String>
)
