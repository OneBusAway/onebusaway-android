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

import org.junit.Assert.assertEquals
import org.junit.Test
import org.onebusaway.android.ui.arrivals.RouteDirectionItem

class StarredStopArrivalsTest {

    private data class Arrival(override val routeId: String, override val eta: Long) : RouteDirectionItem {
        override val lineName: String = routeId.substringAfter('_')
        override val headsign: String? = null
    }

    private val arrivals = listOf(
        Arrival("1_40", 1),
        Arrival("1_40", 2),
        Arrival("1_40", 3),
        Arrival("2_40", 4),
        Arrival("1_7", 5),
        Arrival("1_7", 6),
        Arrival("1_8", 7)
    )

    @Test
    fun `hidden arrivals do not use up any of the three badges`() {
        // Route 2_40 shares a display name with 1_40, but only 1_40 is hidden.
        assertEquals(arrivals.subList(3, 6), nextVisibleArrivals(arrivals, setOf("1_40")))
    }

    @Test
    fun `showing all routes brings back the first three arrivals`() {
        assertEquals(arrivals.take(3), nextVisibleArrivals(arrivals, emptySet()))
    }

    @Test
    fun `no badges when every upcoming arrival is hidden`() {
        val hidden = setOf("1_40", "2_40", "1_7", "1_8")
        assertEquals(emptyList<Arrival>(), nextVisibleArrivals(arrivals, hidden))
    }
}
