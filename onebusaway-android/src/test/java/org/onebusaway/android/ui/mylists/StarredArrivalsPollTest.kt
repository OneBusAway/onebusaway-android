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

import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.onebusaway.android.time.WallTime

@OptIn(ExperimentalCoroutinesApi::class)
class StarredArrivalsPollTest {
    private val badges = listOf(ArrivalBadge("40 - 5 min", 0))
    private val failure = Result.failure<List<ArrivalBadge>>(IllegalStateException("offline"))

    @Test
    fun `failed refresh preserves one snapshot then expires it`() = runTest {
        var calls = 0
        val states = starredArrivalsPoll(now = { WallTime(testScheduler.currentTime) }, rateLimitedFor = { null }) {
            mapOf("stop" to if (calls++ == 0) Result.success(badges) else failure)
        }.take(3).toList()
        assertEquals(StopArrivals.Loaded(badges, WallTime(0)), states[0]["stop"])
        assertEquals(StopArrivals.Loaded(badges, WallTime(0), isStale = true), states[1]["stop"])
        assertEquals(StopArrivals.Error, states[2]["stop"])
        assertEquals(120_000L, testScheduler.currentTime)
    }

    @Test
    fun `successful empty response replaces old arrivals and advances timestamp`() = runTest {
        var calls = 0
        val states = starredArrivalsPoll(now = { WallTime(testScheduler.currentTime) }, rateLimitedFor = { null }) {
            mapOf("stop" to Result.success(if (calls++ == 0) badges else emptyList()))
        }.take(2).toList()
        assertEquals(StopArrivals.Loaded(emptyList(), WallTime(60_000)), states[1]["stop"])
    }

    @Test
    fun `initial failure is an error and recovery shows fresh data`() = runTest {
        var calls = 0
        val states = starredArrivalsPoll(now = { WallTime(testScheduler.currentTime) }, rateLimitedFor = { null }) {
            mapOf("stop" to if (calls++ == 0) failure else Result.success(badges))
        }.take(2).toList()
        assertEquals(StopArrivals.Error, states[0]["stop"])
        assertEquals(StopArrivals.Loaded(badges, WallTime(60_000)), states[1]["stop"])
    }

    @Test
    fun `rate limit retries early once without a repeated request burst`() = runTest {
        val calls = mutableListOf<Long>()
        starredArrivalsPoll(rateLimitedFor = { 10.seconds }) {
            calls += testScheduler.currentTime
            mapOf("stop" to failure)
        }.take(3).toList()
        assertEquals(listOf(0L, 10_000L, 70_000L), calls)
    }

    @Test
    fun `one failing stop does not mark another stops arrivals stale`() = runTest {
        var calls = 0
        val states = starredArrivalsPoll(rateLimitedFor = { null }) {
            mapOf("a" to Result.success(badges), "b" to if (calls++ == 0) Result.success(badges) else failure)
        }.take(2).toList()
        assertEquals(false, (states[1]["a"] as StopArrivals.Loaded).isStale)
        assertTrue((states[1]["b"] as StopArrivals.Loaded).isStale)
    }

    @Test
    fun `cancelled fetch propagates without an error state or retry`() = runTest {
        var calls = 0
        try {
            starredArrivalsPoll(rateLimitedFor = { null }) {
                calls++
                throw CancellationException("screen closed")
            }.toList()
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, calls)
        }
    }

    @Test
    fun `a new collection does not inherit stale data from the old screen`() = runTest {
        var calls = 0
        val poll = starredArrivalsPoll(rateLimitedFor = { null }) {
            mapOf("stop" to if (calls++ == 0) Result.success(badges) else failure)
        }
        poll.take(1).toList()
        assertEquals(StopArrivals.Error, poll.take(1).toList().single()["stop"])
    }
}
