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

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.onebusaway.android.time.WallTime

internal fun starredArrivalsPoll(
    now: () -> WallTime = WallTime::now,
    rateLimitedFor: () -> Duration?,
    fetch: suspend () -> Map<String, Result<List<ArrivalBadge>>>
): Flow<Map<String, StopArrivals>> = flow {
    var previous = emptyMap<String, StopArrivals>()
    var earlyRetryAllowed = true
    while (true) {
        currentCoroutineContext().ensureActive()
        val results = fetch()
        val updatedAt = now()
        val current = results.mapValues { (id, result) ->
            result.fold(
                onSuccess = { StopArrivals.Loaded(it, updatedAt) },
                onFailure = {
                    val old = previous[id] as? StopArrivals.Loaded
                    if (old != null && !old.isStale) old.copy(isStale = true) else StopArrivals.Error
                }
            )
        }
        emit(current)
        previous = current
        val failed = results.values.any { it.isFailure }
        val retryAfter = if (failed && earlyRetryAllowed) rateLimitedFor() else null
        earlyRetryAllowed = !failed
        delay(retryAfter?.coerceAtMost(60.seconds) ?: 60.seconds)
    }
}
