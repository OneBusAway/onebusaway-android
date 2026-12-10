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

import org.junit.Assert.assertEquals
import org.junit.Test
import org.onebusaway.android.ui.arrivals.ArrivalDisplayMode.ROUTE
import org.onebusaway.android.ui.arrivals.ArrivalDisplayMode.TIME

/** JVM tests for [widgetLayout]: which rows a widget of a given size gets, and how many. */
class WidgetLayoutTest {

    // Roughly what a Pixel launcher reports for these cell counts.
    private val oneByOne = WidgetSize(80, 100)
    private val twoByOne = WidgetSize(180, 100)
    private val twoByTwo = WidgetSize(180, 216)
    private val fourByOne = WidgetSize(380, 100)
    private val fourByTwo = WidgetSize(380, 216)
    private val fourByThree = WidgetSize(380, 332)

    @Test
    fun `route display is one line per route, taller where the rows have the height`() {
        assertEquals(WidgetLayout(WidgetRowStyle.ROUTE_TALL, 3), widgetLayout(ROUTE, fourByThree, routeCount = 3))
        assertEquals(WidgetLayout(WidgetRowStyle.ROUTE_LINE, 3), widgetLayout(ROUTE, fourByTwo, routeCount = 3))
        assertEquals(WidgetLayout(WidgetRowStyle.ROUTE_TALL, 2), widgetLayout(ROUTE, fourByTwo, routeCount = 2))
        // 179x198 is what a Pixel launcher reports for two cells by two.
        assertEquals(WidgetLayout(WidgetRowStyle.ROUTE_TALL, 2), widgetLayout(ROUTE, WidgetSize(179, 198), routeCount = 2))
        assertEquals(WidgetLayout(WidgetRowStyle.ROUTE_LINE, 3), widgetLayout(ROUTE, WidgetSize(179, 198), routeCount = 3))
    }

    @Test
    fun `one cell tall is the same strip whatever the display or width`() {
        val strip = WidgetLayout(WidgetRowStyle.STRIP, 1)
        for (size in listOf(oneByOne, twoByOne, fourByOne)) {
            assertEquals(strip, widgetLayout(ROUTE, size, routeCount = 3))
            assertEquals(strip, widgetLayout(TIME, size, routeCount = 3))
        }
    }

    @Test
    fun `one cell wide stacks the strip's pills, about one per cell, in either display`() {
        for (mode in listOf(ROUTE, TIME)) {
            // 82x198 is what a Pixel launcher reports for one cell by two.
            assertEquals(WidgetLayout(WidgetRowStyle.STACK, 2), widgetLayout(mode, WidgetSize(82, 198), routeCount = 3))
            assertEquals(WidgetLayout(WidgetRowStyle.STACK, 3), widgetLayout(mode, WidgetSize(82, 290), routeCount = 3))
        }
    }

    @Test
    fun `a narrow route display shows as many routes as fit, never more than are configured`() {
        assertEquals(WidgetLayout(WidgetRowStyle.ROUTE_LINE, 3), widgetLayout(ROUTE, twoByTwo, routeCount = 3))
        assertEquals(WidgetLayout(WidgetRowStyle.ROUTE_TALL, 2), widgetLayout(ROUTE, twoByTwo, routeCount = 2))
    }

    @Test
    fun `time display keeps the board row only when enough of them fit`() {
        assertEquals(WidgetLayout(WidgetRowStyle.TIME_FULL, 4), widgetLayout(TIME, fourByThree, routeCount = 3))
        assertEquals(WidgetLayout(WidgetRowStyle.TIME_COMPACT, 3), widgetLayout(TIME, fourByTwo, routeCount = 3))
    }

    @Test
    fun `time display does not depend on how many routes are configured`() {
        assertEquals(widgetLayout(TIME, twoByTwo, routeCount = 1), widgetLayout(TIME, twoByTwo, routeCount = 3))
        assertEquals(WidgetLayout(WidgetRowStyle.TIME_NARROW, 3), widgetLayout(TIME, twoByTwo, routeCount = 3))
    }

    @Test
    fun `a very tall time display stops at the row cap`() {
        assertEquals(WidgetLayout(WidgetRowStyle.TIME_FULL, 6), widgetLayout(TIME, WidgetSize(380, 900), routeCount = 3))
    }

    @Test
    fun `a widget the launcher has not sized yet still gets one row`() {
        assertEquals(1, widgetLayout(ROUTE, WidgetSize(0, 0), routeCount = 3).rows)
        assertEquals(1, widgetLayout(TIME, WidgetSize(0, 0), routeCount = 3).rows)
    }
}
