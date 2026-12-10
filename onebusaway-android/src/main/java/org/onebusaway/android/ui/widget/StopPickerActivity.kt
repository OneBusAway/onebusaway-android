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

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import org.onebusaway.android.R
import org.onebusaway.android.api.data.LocationSearchDataSource
import org.onebusaway.android.database.oba.StopDao
import org.onebusaway.android.database.oba.StopListRow
import org.onebusaway.android.database.oba.customStopName
import org.onebusaway.android.location.SearchCenter
import org.onebusaway.android.region.RegionRepository
import org.onebusaway.android.ui.compose.components.LoadingContent
import org.onebusaway.android.ui.compose.components.ObaTopAppBar
import org.onebusaway.android.ui.compose.components.StopRowContent
import org.onebusaway.android.ui.compose.theme.ObaTheme
import org.onebusaway.android.ui.mylists.recentCutoff
import org.onebusaway.android.ui.mylists.rememberSearchVm
import org.onebusaway.android.ui.search.DefaultStopSearchRepository
import org.onebusaway.android.ui.search.SearchField
import org.onebusaway.android.ui.search.SearchUiState
import org.onebusaway.android.ui.search.StopSearchResult

/**
 * Lets the user pick a stop for the Stop Times widget: starred stops, then recently viewed stops
 * (the same "recent" window the My Lists tab uses, [recentCutoff]), under a search box. Typing in it
 * narrows both lists to the names that contain the text, and looks the text up as a stop number or
 * name with the app's own stop search ([DefaultStopSearchRepository]), for a stop in neither list. Returns `RESULT_OK` with
 * [EXTRA_STOP_ID]/[EXTRA_STOP_NAME] set once a stop is tapped.
 */
@AndroidEntryPoint
class StopPickerActivity : ComponentActivity() {

    @Inject
    lateinit var stopDao: StopDao

    @Inject
    lateinit var regionRepository: RegionRepository

    @Inject
    lateinit var searchCenter: SearchCenter

    @Inject
    lateinit var locationSearch: LocationSearchDataSource

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val starred = regionRepository.region.flatMapLatest { stopDao.starredByName(it?.id) }
        val recent = regionRepository.region.flatMapLatest { stopDao.recents(recentCutoff(), it?.id) }

        setContent {
            ObaTheme {
                val starredStops by starred.collectAsStateWithLifecycle(initialValue = emptyList())
                val recentStops by recent.collectAsStateWithLifecycle(initialValue = emptyList())
                val search = rememberSearchVm("widget.stops.search") {
                    DefaultStopSearchRepository(searchCenter, applicationContext, locationSearch, alsoByName = true)::search
                }
                val query by search.query.collectAsStateWithLifecycle()
                val found by search.state.collectAsStateWithLifecycle()
                StopPickerScreen(
                    starred = starredStops,
                    recent = recentStops,
                    query = query,
                    onQueryChange = search::onQueryChange,
                    found = found,
                    onStopPicked = { id, name ->
                        setResult(RESULT_OK, Intent().putExtra(EXTRA_STOP_ID, id).putExtra(EXTRA_STOP_NAME, name))
                        finish()
                    },
                    onBack = ::finish
                )
            }
        }
    }

    companion object {
        const val EXTRA_STOP_ID = "stop_id"
        const val EXTRA_STOP_NAME = "stop_name"
    }
}

@Composable
private fun StopPickerScreen(
    starred: List<StopListRow>,
    recent: List<StopListRow>,
    query: String,
    onQueryChange: (String) -> Unit,
    found: SearchUiState<StopSearchResult>,
    onStopPicked: (id: String, name: String) -> Unit,
    onBack: () -> Unit
) {
    val text = query.trim()
    val searching = text.isNotEmpty()
    fun List<StopListRow>.matching() = if (searching) filter { it.uiName.orEmpty().contains(text, ignoreCase = true) } else this
    val starredShown = starred.matching()
    val recentShown = recent.matching()
    val pick = { stop: StopListRow -> onStopPicked(stop.id, stop.uiName.orEmpty()) }

    Scaffold(
        topBar = { ObaTopAppBar(title = stringResource(R.string.widget_config_select_a_stop), onBack = onBack) }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SearchField(query, onQueryChange, stringResource(R.string.widget_picker_search_hint))
            LazyColumn(Modifier.fillMaxSize()) {
                // While searching, a list with no match is left out rather than shown as empty.
                if (!searching || starredShown.isNotEmpty()) {
                    item(key = "starred_header") { SectionHeader(stringResource(R.string.my_starred_title)) }
                    if (starredShown.isEmpty()) item(key = "starred_empty") { EmptyRow(stringResource(R.string.my_no_starred_stops)) }
                    items(starredShown, key = { "starred_${it.id}" }) { StopRow(it.uiName.orEmpty(), it.direction.orEmpty(), it.favorite == 1, customStopName(it.userName) != null) { pick(it) } }
                }
                if (!searching || recentShown.isNotEmpty()) {
                    item(key = "recent_header") { SectionHeader(stringResource(R.string.my_recent_title)) }
                    if (recentShown.isEmpty()) item(key = "recent_empty") { EmptyRow(stringResource(R.string.my_no_recent_stops)) }
                    items(recentShown, key = { "recent_${it.id}" }) { StopRow(it.uiName.orEmpty(), it.direction.orEmpty(), it.favorite == 1, customStopName(it.userName) != null) { pick(it) } }
                }
                if (searching) {
                    item(key = "found_header") { SectionHeader(stringResource(R.string.widget_picker_all_stops)) }
                    when (found) {
                        // The search waits for a pause in typing, so until it answers it is on its way.
                        SearchUiState.Idle, SearchUiState.Searching -> item(key = "found_searching") {
                            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { LoadingContent() }
                        }

                        SearchUiState.Error -> item(key = "found_error") { EmptyRow(stringResource(R.string.generic_comm_error)) }

                        is SearchUiState.Results -> {
                            if (found.items.isEmpty()) item(key = "found_empty") { EmptyRow(stringResource(R.string.find_hint_noresults)) }
                            items(found.items, key = { "found_${it.id}" }) { stop ->
                                StopRow(stop.name, stop.direction, stop.isFavorite, stop.isCustomName) { onStopPicked(stop.id, stop.name) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
    )
}

@Composable
private fun EmptyRow(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(20.dp)
    )
}

/** A stop to pick, drawn as the app's other stop lists draw one. */
@Composable
private fun StopRow(name: String, direction: String, isFavorite: Boolean, isCustomName: Boolean, onClick: () -> Unit) {
    StopRowContent(
        name = name,
        direction = direction,
        isFavorite = isFavorite,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        isCustomName = isCustomName
    )
}
