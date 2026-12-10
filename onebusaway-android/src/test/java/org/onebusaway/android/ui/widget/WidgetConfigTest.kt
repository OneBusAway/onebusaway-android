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

/** JVM tests for a [WidgetConfig] holding several stops. */
class WidgetConfigTest {

    private val deployment = WidgetDeployment(customApiUrl = null, regionId = 1L, displayName = "Puget Sound")
    private val home = WidgetStop("1_1", "Pine St", mapOf("1_100" to "A"))
    private val work = WidgetStop("1_2", "3rd Ave", mapOf("1_200" to "B"))
    private val gym = WidgetStop("1_3", "Union St", mapOf("1_300" to "C"))
    private val all = listOf(home, work, gym)

    private fun showing(index: Int, name: String = "") = WidgetConfig.of(all, index, name, deployment, arrivalDisplay = null, times = WidgetTimes())

    @Test
    fun `the shown stop is the config's own, and the rider's order survives`() {
        val config = showing(1)

        assertEquals(work.stopId, config.stopId)
        assertEquals("3rd Ave", config.title)
        assertEquals(work.routeShortNames, config.routeShortNames)
        assertEquals(all, config.stops)
    }

    @Test
    fun `each next stop follows the rider's order and wraps to the first`() {
        val shown = generateSequence(showing(0)) { it.showingNextStop() }.take(4).toList()

        assertEquals(listOf("Pine St", "3rd Ave", "Union St", "Pine St"), shown.map { it.title })
        assertEquals(listOf(0, 1, 2, 0), shown.map { it.position })
        shown.forEach { assertEquals(all, it.stops) }
    }

    @Test
    fun `a widget's own name titles every stop`() {
        val shown = generateSequence(showing(0, name = "Commute")) { it.showingNextStop() }.take(3).toList()

        assertEquals(listOf("Commute", "Commute", "Commute"), shown.map { it.title })
        assertEquals(listOf("Pine St", "3rd Ave", "Union St"), shown.map { it.stopName })
    }

    @Test
    fun `a config saved before widgets held several stops is one stop`() {
        val old = """{"stopId":"1_1","stopName":"Pine St","widgetName":"Home","deployment":{"customApiUrl":null,"regionId":1,"displayName":"Puget Sound"},"routeShortNames":{"1_100":"A"}}"""
        val config = WidgetPrefs.decodeConfig(old)!!

        assertEquals(1, config.stopCount)
        assertEquals(listOf(home), config.stops)
        assertEquals(config, config.showingNextStop())
    }
}
