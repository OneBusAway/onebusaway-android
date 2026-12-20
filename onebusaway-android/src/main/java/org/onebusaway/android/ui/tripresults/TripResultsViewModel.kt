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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.onebusaway.android.directions.model.TripItinerary

/**
 * Holds the trip-planning results: the option cards, which one is selected, and the selected
 * itinerary's directions. The [TripItinerary] objects are kept as opaque tokens and handed back to
 * the repository to re-summarize/re-generate directions on selection. [selectedItinerary] drives a
 * re-point of the declarative map when a different option is selected.
 */
@HiltViewModel
class TripResultsViewModel @Inject constructor(
    private val repository: TripResultsRepository
) : ViewModel() {

    private val _state = MutableStateFlow<TripResultsUiState>(TripResultsUiState.Loading)
    val state: StateFlow<TripResultsUiState> = _state.asStateFlow()

    /** Emits the chosen itinerary so the screen can re-point the map, including on a re-tap. */
    private val _selectedItinerary = MutableSharedFlow<TripItinerary>(extraBufferCapacity = 1)
    val selectedItinerary: SharedFlow<TripItinerary> = _selectedItinerary.asSharedFlow()

    // The plan being shown, or null before the first seed, and the generation it was seeded from —
    // see [seedPlan].
    private var plan: List<TripItinerary>? = null
    private var seededGeneration: Long? = null
    private var selectedIndex: Int = 0
    private var loadJob: Job? = null

    /**
     * Seeds a new plan, or applies an explicit resume's [resumeIndex] even to the plan already seeded.
     * A null index means there is no resume to consume: a new plan opens on option zero, while a
     * remounted sheet keeps the rider's selection. The return value tells the sheet to draw the chosen
     * option and consume the resume.
     *
     * "New" is judged by [generation] (`PlanResult.Success.generation`), never by the itineraries: a
     * re-plan can come back structurally equal to what is on screen and is still a new plan, while
     * the same plan re-offered by a rebuilt composition (#2274) is not.
     */
    fun seedPlan(
        generation: Long,
        itineraries: List<TripItinerary>,
        resumeIndex: Int?
    ): Boolean {
        if (generation == seededGeneration && resumeIndex == null) return false
        seededGeneration = generation
        plan = itineraries
        selectedIndex = (resumeIndex ?: 0).coerceIn(0, (itineraries.size - 1).coerceAtLeast(0))
        load()
        return true
    }

    /** The itinerary of the option currently selected, or null before any plan is seeded. */
    fun currentItinerary(): TripItinerary? = plan?.getOrNull(selectedIndex)

    /**
     * Tapping an option card re-points the map at its itinerary (framing the whole trip) — even when
     * that option is already selected, so a re-tap re-frames after the user has zoomed into a leg. Only
     * a *change* of option reloads its directions.
     */
    fun selectOption(index: Int) {
        val itineraries = plan ?: return
        if (index !in itineraries.indices) return
        val changed = index != selectedIndex
        selectedIndex = index
        _selectedItinerary.tryEmit(itineraries[index])
        if (changed) load()
    }

    private fun load() {
        val snapshotPlan = plan.orEmpty()
        val snapshotIndex = selectedIndex
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            repository.summarize(snapshotPlan).fold(
                onSuccess = { options ->
                    val selected = snapshotPlan.getOrNull(snapshotIndex)
                    val directions = selected
                        ?.let { repository.directionsFor(it).getOrDefault(emptyList()) }
                        .orEmpty()
                    ensureActive()
                    _state.value = TripResultsUiState.Success(
                        options = options,
                        selectedIndex = snapshotIndex,
                        // Each leg carries its own alerts (#2143), attached as the log is built, so an
                        // alert can't lag or outlive the leg it is drawn under.
                        directions = directions
                    )
                },
                onFailure = { error ->
                    ensureActive()
                    _state.value = TripResultsUiState.Error(error.message.orEmpty())
                }
            )
        }
    }
}
