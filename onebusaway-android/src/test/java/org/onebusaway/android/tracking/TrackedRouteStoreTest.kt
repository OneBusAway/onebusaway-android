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
package org.onebusaway.android.tracking

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.onebusaway.android.testing.FakePreferencesRepository
import org.onebusaway.android.time.WallTime

/** The tracked set as riders mutate it, and its survival across a process death. */
class TrackedRouteStoreTest {

    private fun route(
        stopId: String = "1_100",
        headsign: String = "Downtown Seattle",
        deploymentKey: String = DEPLOYMENT_KEY
    ) = TrackedRoute(
        key = TrackedRouteKey(stopId, "1_40", headsign, deploymentKey),
        routeName = "40",
        stopName = "Pine St & 3rd Ave",
        stopLat = 47.61,
        stopLon = -122.33
    )

    /** The same row as the store holds it: [TrackedRouteStore.track] stamps when the session began. */
    private fun tracked(
        stopId: String = "1_100",
        headsign: String = "Downtown Seattle",
        deploymentKey: String = DEPLOYMENT_KEY
    ) = route(stopId, headsign, deploymentKey).copy(startedAtMs = NOW.epochMs)

    private fun store(
        preferences: FakePreferencesRepository = FakePreferencesRepository(),
        deployment: () -> String = { DEPLOYMENT_KEY }
    ) = TrackedRouteStore(preferences, deployment)

    @Test
    fun `tracking a row records it`() {
        val store = store()

        store.track(route(), NOW)

        assertEquals(listOf(tracked()), store.routes.value)
        assertTrue(store.isTracking(route().key))
    }

    @Test
    fun `the tracked set survives a process death`() {
        val preferences = FakePreferencesRepository()
        store(preferences).track(route(), NOW)

        // A fresh store over the same storage is what a sticky service restart sees.
        assertEquals(listOf(tracked()), store(preferences).routes.value)
    }

    @Test
    fun `untracking the last row clears the stored slot`() {
        val preferences = FakePreferencesRepository()
        val store = store(preferences)
        store.track(route(), NOW)

        store.untrack(route().key)

        assertEquals(emptyList<TrackedRoute>(), store.routes.value)
        assertEquals(emptyList<TrackedRoute>(), store(preferences).routes.value)
    }

    @Test
    fun `the notification action untracks the row its card was posted for`() {
        val store = store()
        store.track(route(stopId = "1_100"), NOW)
        store.track(route(stopId = "1_200"), NOW)

        store.untrackById(route(stopId = "1_100").id)

        assertEquals(listOf(tracked(stopId = "1_200")), store.routes.value)
    }

    @Test
    fun `an untracked row is no longer reported as tracked`() {
        val store = store()
        store.track(route(headsign = "Downtown Seattle"), NOW)
        store.track(route(headsign = "Ballard"), NOW)

        store.untrack(route(headsign = "Ballard").key)

        assertTrue(store.isTracking(route(headsign = "Downtown Seattle").key))
        assertFalse(store.isTracking(route(headsign = "Ballard").key))
    }

    @Test
    fun `the key overlay follows the tracked set`() = runTest {
        val store = store()
        store.track(route(), NOW)

        assertEquals(setOf(route().key), store.trackedKeys.first())
    }

    @Test
    fun `untracking a batch removes exactly those rows`() {
        val store = store()
        store.track(route(stopId = "1_100"), NOW)
        store.track(route(stopId = "1_200"), NOW)
        store.track(route(stopId = "1_300"), NOW)

        store.untrackAll(listOf(route(stopId = "1_100").key, route(stopId = "1_300").key))

        assertEquals(listOf(tracked(stopId = "1_200")), store.routes.value)
    }

    @Test
    fun `clearing removes everything in the current deployment`() {
        val preferences = FakePreferencesRepository()
        val seattle = "https://seattle.oba.example.com/"
        val tampa = "https://tampa.oba.example.com/"
        var active = seattle
        val store = store(preferences) { active }
        store.track(route(stopId = "1_100", deploymentKey = seattle), NOW)
        store.track(route(stopId = "1_200", deploymentKey = seattle), NOW)
        active = tampa
        store.refreshDeployment()
        store.track(route(stopId = "2_100", deploymentKey = tampa), NOW)

        active = seattle
        store.refreshDeployment()
        store.clear()

        assertEquals(emptyList<TrackedRoute>(), store.routes.value)
        active = tampa
        store.refreshDeployment()
        assertEquals(listOf(tracked(stopId = "2_100", deploymentKey = tampa)), store.routes.value)
    }

    @Test
    fun `tracking stamps when the session began`() {
        val store = store()

        store.track(route(), NOW)

        assertEquals(NOW, store.routes.value.single().startedAt)
    }

    @Test
    fun `re-tracking a live row re-dates it`() {
        // Asking again is asking for the whole session again, not the tail of the old one — otherwise
        // a row re-tracked all afternoon would still retire on the first tap's clock.
        val store = store()
        store.track(route(), NOW)

        val later = WallTime(NOW.epochMs + 60_000)
        store.track(route(), later)

        assertEquals(later, store.routes.value.single().startedAt)
    }

    // What a stored list breaking the tracked-set invariants does is pinned on the decoder instead
    // (TrackedRouteTest): rejecting one makes load() log the discard, and android.util.Log is
    // unmocked in plain JVM tests.

    @Test
    fun `restoring puts back the list a failed track promoted away from`() {
        // The rollback a refused foreground start needs: the tap re-tracked a row that was already
        // running, so undoing it means the previous order, not untracking the row.
        val store = store()
        store.track(route(stopId = "1_100"), NOW)
        store.track(route(stopId = "1_200"), NOW)
        val before = store.snapshot()

        store.track(route(stopId = "1_100"), NOW)
        store.restore(before)

        assertEquals(before, store.routes.value)
    }

    @Test
    fun `restoring a pre-track snapshot recovers a row evicted from another deployment`() {
        val preferences = FakePreferencesRepository()
        val seattle = "https://seattle.oba.example.com/"
        val tampa = "https://tampa.oba.example.com/"
        var active = tampa
        val store = store(preferences) { active }
        val tampaRoute = route(stopId = "2_200", deploymentKey = tampa)
        store.track(tampaRoute, NOW)

        active = seattle
        store.refreshDeployment()
        val a1 = route(stopId = "1_100", deploymentKey = seattle)
        val a2 = route(stopId = "1_200", deploymentKey = seattle)
        val a3 = route(stopId = "1_300", deploymentKey = seattle)
        store.track(a1, NOW)
        store.track(a2, NOW)

        // Tracking a third route in Seattle hits MAX_TRACKED_ROUTES (3) and evicts Tampa's row.
        val before = store.snapshot()
        store.track(a3, NOW)
        active = tampa
        store.refreshDeployment()
        assertEquals(emptyList<TrackedRoute>(), store.routes.value)

        // Restoring the pre-track snapshot brings back both Seattle's prior order and Tampa's row.
        active = seattle
        store.refreshDeployment()
        store.restore(before)
        assertEquals(listOf(tracked(stopId = "1_200", deploymentKey = seattle), tracked(stopId = "1_100", deploymentKey = seattle)), store.routes.value)

        active = tampa
        store.refreshDeployment()
        assertEquals(listOf(tracked(stopId = "2_200", deploymentKey = tampa)), store.routes.value)
    }

    @Test
    fun `a restored list is what a later process sees`() {
        val preferences = FakePreferencesRepository()
        val store = store(preferences)
        store.track(route(), NOW)

        store.restore(emptyList())

        assertEquals(emptyList<TrackedRoute>(), store(preferences).routes.value)
    }

    @Test
    fun `region switch filters out stale tracked routes`() {
        val preferences = FakePreferencesRepository()
        val seattle = "https://seattle.oba.example.com/"
        val tampa = "https://tampa.oba.example.com/"

        // Track in Seattle
        val storeSeattle = store(preferences) { seattle }
        storeSeattle.track(route(stopId = "1_100", deploymentKey = seattle), NOW)

        // Switch to Tampa - stale routes should be filtered out
        val storeTampa = store(preferences) { tampa }

        // Seattle route should not appear in Tampa
        assertEquals(emptyList<TrackedRoute>(), storeTampa.routes.value)

        // Track a new route in Tampa
        storeTampa.track(route(stopId = "2_200", deploymentKey = tampa), NOW)

        // Only Tampa route should be visible
        assertEquals(1, storeTampa.routes.value.size)
        assertEquals("2_200", storeTampa.routes.value[0].key.stopId)

        // Switch back to Seattle - Seattle route should reappear
        val storeSeattleAgain = store(preferences) { seattle }
        assertEquals(1, storeSeattleAgain.routes.value.size)
        assertEquals("1_100", storeSeattleAgain.routes.value[0].key.stopId)
    }

    @Test
    fun `refreshDeployment updates routes when the active deployment changes at runtime`() {
        val preferences = FakePreferencesRepository()
        val seattle = "https://seattle.oba.example.com/"
        val tampa = "https://tampa.oba.example.com/"
        var active = seattle
        val store = store(preferences) { active }
        val seattleRoute = route(stopId = "1_100", deploymentKey = seattle)
        store.track(seattleRoute, NOW)

        active = tampa
        store.refreshDeployment()

        assertEquals(emptyList<TrackedRoute>(), store.routes.value)
        assertFalse(store.isTracking(seattleRoute.key))

        active = seattle
        store.refreshDeployment()

        assertEquals(1, store.routes.value.size)
        assertTrue(store.isTracking(seattleRoute.key))
    }

    @Test
    fun `clearStaleDeployments drops other deployments but ignores a blank deployment`() {
        val preferences = FakePreferencesRepository()
        val seattle = "https://seattle.oba.example.com/"
        val tampa = "https://tampa.oba.example.com/"
        var active = seattle
        val store = store(preferences) { active }
        store.track(route(stopId = "1_100", deploymentKey = seattle), NOW)

        // Blank deployment before region seeding must not wipe persisted rows.
        active = ""
        store.refreshDeployment()
        store.clearStaleDeployments()
        assertEquals(emptyList<TrackedRoute>(), store.routes.value)

        active = seattle
        store.refreshDeployment()
        assertEquals(1, store.routes.value.size)

        // With a concrete deployment active, stale rows from other deployments are dropped.
        active = tampa
        store.refreshDeployment()
        store.clearStaleDeployments()
        active = seattle
        store.refreshDeployment()
        assertEquals(emptyList<TrackedRoute>(), store.routes.value)
    }

    private companion object {
        const val DEPLOYMENT_KEY = "https://oba.example.com/"
        val NOW = WallTime(1_700_000_000_000L)
    }
}
