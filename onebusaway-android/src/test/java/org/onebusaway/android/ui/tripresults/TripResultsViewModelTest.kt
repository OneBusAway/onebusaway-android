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
package org.onebusaway.android.ui.tripresults

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.onebusaway.android.directions.model.TripItinerary
import org.onebusaway.android.testing.MainDispatcherRule
import org.onebusaway.android.time.ServerTime
import org.onebusaway.android.ui.compose.components.RouteBadge
import org.onebusaway.android.ui.compose.components.RouteBadgeJoin

@OptIn(ExperimentalCoroutinesApi::class)
class TripResultsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val options = listOf(
        option("8"),
        option("48")
    )

    private fun option(shortName: String) = ItineraryOption(
        symbols = listOf(ModeSymbol.Transit(LegBadge(listOf(RouteBadge(shortName, routeColor = null)), TransitMode.BUS, RouteBadgeJoin.ANY_OF))),
        durationMinutes = 30,
        startTime = ServerTime(0L),
        endTime = ServerTime(30 * 60_000L)
    )

    /** Treats itineraries as opaque tokens (as the ViewModel does) and returns canned projections. */
    private class FakeTripResultsRepository(
        var summary: Result<List<ItineraryOption>>,
        var directions: Result<List<TripLogEntry>> = Result.success(emptyList())
    ) : TripResultsRepository {
        val directionsForCalls = mutableListOf<TripItinerary>()
        override suspend fun summarize(itineraries: List<TripItinerary>) = summary
        override suspend fun directionsFor(itinerary: TripItinerary): Result<List<TripLogEntry>> {
            directionsForCalls.add(itinerary)
            return directions
        }
    }

    private fun itineraries(count: Int): List<TripItinerary> = List(count) { TripItinerary() }

    @Test
    fun `initial state is Loading before itineraries are set`() = runTest {
        val viewModel = TripResultsViewModel(FakeTripResultsRepository(Result.success(options)))
        assertEquals(TripResultsUiState.Loading, viewModel.state.value)
    }

    @Test
    fun `seedPlan emits Success with the options and selected index`() = runTest {
        val viewModel = TripResultsViewModel(FakeTripResultsRepository(Result.success(options)))
        viewModel.seedPlan(generation = 1, itineraries = itineraries(2), resumeIndex = 1)
        advanceUntilIdle()
        val state = viewModel.state.value as TripResultsUiState.Success
        assertEquals(options, state.options)
        assertEquals(1, state.selectedIndex)
    }

    @Test
    fun `re-seeding the very same plan is refused and keeps the rider's selection`() = runTest {
        // The #2274 path: the sheet is re-mounted (HOME's composition rebuilt under the trip view a
        // vehicle tap opened), so it re-runs its seed with no pending resume. This must not overwrite
        // the option the rider picked while it was on screen.
        val repository = FakeTripResultsRepository(Result.success(options))
        val viewModel = TripResultsViewModel(repository)
        val plan = itineraries(2)
        viewModel.seedPlan(generation = 1, itineraries = plan, resumeIndex = 0)
        advanceUntilIdle()
        viewModel.selectOption(1)
        advanceUntilIdle()
        repository.directionsForCalls.clear()

        val seeded = viewModel.seedPlan(generation = 1, itineraries = plan, resumeIndex = null)
        advanceUntilIdle()

        assertFalse(seeded)
        assertEquals(1, (viewModel.state.value as TripResultsUiState.Success).selectedIndex)
        assertTrue(repository.directionsForCalls.isEmpty())
    }

    @Test
    fun `explicit resume of the cached plan restores its option and is accepted for consumption`() = runTest {
        for (pinnedIndex in 0..1) {
            val repository = FakeTripResultsRepository(Result.success(options))
            val viewModel = TripResultsViewModel(repository)
            val plan = itineraries(2)
            viewModel.seedPlan(generation = 1, itineraries = plan, resumeIndex = pinnedIndex)
            advanceUntilIdle()
            viewModel.selectOption(1 - pinnedIndex)
            advanceUntilIdle()
            repository.directionsForCalls.clear()

            assertTrue(viewModel.seedPlan(generation = 1, itineraries = plan, resumeIndex = pinnedIndex))
            advanceUntilIdle()
            assertEquals(pinnedIndex, (viewModel.state.value as TripResultsUiState.Success).selectedIndex)
            assertTrue(viewModel.currentItinerary() === plan[pinnedIndex])
            assertEquals(listOf(plan[pinnedIndex]), repository.directionsForCalls)

            // Consuming the request recomposes the sheet with null, which must now be a no-op.
            repository.directionsForCalls.clear()
            assertFalse(viewModel.seedPlan(generation = 1, itineraries = plan, resumeIndex = null))
            advanceUntilIdle()
            assertTrue(repository.directionsForCalls.isEmpty())

            // A subsequent fresh plan has no lingering resume index.
            assertTrue(viewModel.seedPlan(generation = 2, itineraries = itineraries(2), resumeIndex = null))
            advanceUntilIdle()
            assertEquals(0, (viewModel.state.value as TripResultsUiState.Success).selectedIndex)
        }
    }

    @Test
    fun `a new plan generation re-seeds even when its itineraries are equal to the old ones`() = runTest {
        // TripItinerary is a data class, so a re-plan can come back structurally equal to what is on
        // screen. It is still a new plan, and opens on the index it was given.
        val repository = FakeTripResultsRepository(Result.success(options))
        val viewModel = TripResultsViewModel(repository)
        val plan = itineraries(2)
        viewModel.seedPlan(generation = 1, itineraries = plan, resumeIndex = 1)
        advanceUntilIdle()
        repository.directionsForCalls.clear()

        val replanned = itineraries(2)
        assertEquals(plan, replanned)
        val seeded = viewModel.seedPlan(generation = 2, itineraries = replanned, resumeIndex = null)
        advanceUntilIdle()

        assertTrue(seeded)
        assertEquals(0, (viewModel.state.value as TripResultsUiState.Success).selectedIndex)
        assertTrue(viewModel.currentItinerary() === replanned[0])
        assertEquals(listOf(replanned[0]), repository.directionsForCalls)
    }

    @Test
    fun `the same generation is refused even when offered a distinct but equal list`() = runTest {
        // The converse: what makes a plan "the same" is its generation, not which list object carries
        // it. A rebuilt composition that hands over an equal copy must not reset the selection.
        val repository = FakeTripResultsRepository(Result.success(options))
        val viewModel = TripResultsViewModel(repository)
        viewModel.seedPlan(generation = 1, itineraries = itineraries(2), resumeIndex = 0)
        advanceUntilIdle()
        viewModel.selectOption(1)
        advanceUntilIdle()
        repository.directionsForCalls.clear()

        assertFalse(viewModel.seedPlan(generation = 1, itineraries = itineraries(2), resumeIndex = null))
        advanceUntilIdle()

        assertEquals(1, (viewModel.state.value as TripResultsUiState.Success).selectedIndex)
        assertTrue(repository.directionsForCalls.isEmpty())
    }

    @Test
    fun `an out-of-range resume index is clamped`() = runTest {
        val viewModel = TripResultsViewModel(FakeTripResultsRepository(Result.success(options)))
        viewModel.seedPlan(generation = 1, itineraries = itineraries(2), resumeIndex = 9)
        advanceUntilIdle()
        assertEquals(1, (viewModel.state.value as TripResultsUiState.Success).selectedIndex)
    }

    @Test
    fun `selectOption updates the index and reloads that itinerary's directions`() = runTest {
        val repository = FakeTripResultsRepository(Result.success(options))
        val viewModel = TripResultsViewModel(repository)
        val list = itineraries(2)
        viewModel.seedPlan(generation = 1, itineraries = list, resumeIndex = 0)
        advanceUntilIdle()
        repository.directionsForCalls.clear()

        viewModel.selectOption(1)
        advanceUntilIdle()

        assertEquals(1, (viewModel.state.value as TripResultsUiState.Success).selectedIndex)
        assertEquals(listOf(list[1]), repository.directionsForCalls)
    }

    @Test
    fun `selectOption ignores the current index and out-of-range indices`() = runTest {
        val repository = FakeTripResultsRepository(Result.success(options))
        val viewModel = TripResultsViewModel(repository)
        viewModel.seedPlan(generation = 1, itineraries = itineraries(2), resumeIndex = 0)
        advanceUntilIdle()
        repository.directionsForCalls.clear()

        viewModel.selectOption(0) // unchanged
        viewModel.selectOption(5) // out of range
        advanceUntilIdle()

        assertTrue(repository.directionsForCalls.isEmpty())
    }

    @Test
    fun `selectOption emits the selected itinerary so the host can update the map`() = runTest {
        val repository = FakeTripResultsRepository(Result.success(options))
        val viewModel = TripResultsViewModel(repository)
        val list = itineraries(2)
        val emitted = mutableListOf<TripItinerary>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.selectedItinerary.collect { emitted.add(it) }
        }
        viewModel.seedPlan(generation = 1, itineraries = list, resumeIndex = 0)
        advanceUntilIdle()

        viewModel.selectOption(1)
        advanceUntilIdle()

        assertEquals(1, emitted.size)
        assertTrue(emitted.single() === list[1])
    }

    @Test
    fun `a summarize failure surfaces Error with the message`() = runTest {
        val viewModel = TripResultsViewModel(
            FakeTripResultsRepository(Result.failure(IOException("boom")))
        )
        viewModel.seedPlan(generation = 1, itineraries = itineraries(1), resumeIndex = 0)
        advanceUntilIdle()

        assertEquals(TripResultsUiState.Error("boom"), viewModel.state.value)
    }

    @Test
    fun `a slower earlier plan load does not overwrite a newer plan or mix indices`() = runTest {
        val planA = itineraries(1)
        val planB = itineraries(2)
        val optionsA = listOf(option("1"))
        val deferredA = CompletableDeferred<Result<List<ItineraryOption>>>()
        var planAEntered = false
        val repository = object : TripResultsRepository {
            override suspend fun summarize(itineraries: List<TripItinerary>): Result<List<ItineraryOption>> = if (itineraries === planA) {
                planAEntered = true
                withContext(NonCancellable) { deferredA.await() }
            } else {
                Result.success(options)
            }

            override suspend fun directionsFor(itinerary: TripItinerary): Result<List<TripLogEntry>> = Result.success(emptyList())
        }
        val viewModel = TripResultsViewModel(repository)

        viewModel.seedPlan(generation = 1, itineraries = planA, resumeIndex = 0)
        runCurrent()
        assertTrue(planAEntered)

        viewModel.seedPlan(generation = 2, itineraries = planB, resumeIndex = null)
        viewModel.selectOption(1)
        advanceUntilIdle()

        deferredA.complete(Result.success(optionsA))
        advanceUntilIdle()

        val state = viewModel.state.value as TripResultsUiState.Success
        assertEquals(options, state.options)
        assertEquals(1, state.selectedIndex)
    }

    @Test
    fun `a slower failing load does not overwrite a newer Success with Error`() = runTest {
        val planA = itineraries(1)
        val planB = itineraries(2)
        val deferredA = CompletableDeferred<Result<List<ItineraryOption>>>()
        var planAEntered = false
        val repository = object : TripResultsRepository {
            override suspend fun summarize(itineraries: List<TripItinerary>): Result<List<ItineraryOption>> = if (itineraries === planA) {
                planAEntered = true
                withContext(NonCancellable) { deferredA.await() }
            } else {
                Result.success(options)
            }

            override suspend fun directionsFor(itinerary: TripItinerary): Result<List<TripLogEntry>> = Result.success(emptyList())
        }
        val viewModel = TripResultsViewModel(repository)

        viewModel.seedPlan(generation = 1, itineraries = planA, resumeIndex = 0)
        runCurrent()
        assertTrue(planAEntered)

        viewModel.seedPlan(generation = 2, itineraries = planB, resumeIndex = 0)
        advanceUntilIdle()

        deferredA.complete(Result.failure(IOException("stale failure")))
        advanceUntilIdle()

        val state = viewModel.state.value as TripResultsUiState.Success
        assertEquals(options, state.options)
        assertEquals(0, state.selectedIndex)
    }
}
