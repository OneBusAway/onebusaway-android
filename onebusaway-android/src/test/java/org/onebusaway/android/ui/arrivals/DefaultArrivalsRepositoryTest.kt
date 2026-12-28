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
package org.onebusaway.android.ui.arrivals

import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.onebusaway.android.api.ObaApiException
import org.onebusaway.android.api.contract.AgencyReference
import org.onebusaway.android.api.contract.ArrivalDeparture
import org.onebusaway.android.api.contract.ArrivalsForStop
import org.onebusaway.android.api.contract.EntryWithReferences
import org.onebusaway.android.api.contract.References
import org.onebusaway.android.api.contract.RouteReference
import org.onebusaway.android.api.contract.StopReference
import org.onebusaway.android.api.contract.TripReference
import org.onebusaway.android.api.data.StopArrivals
import org.onebusaway.android.api.data.StopArrivalsDataSource
import org.onebusaway.android.database.oba.ImportGate
import org.onebusaway.android.database.oba.RouteFavorites
import org.onebusaway.android.database.oba.ServiceAlertDao
import org.onebusaway.android.database.oba.ServiceAlertRecord
import org.onebusaway.android.database.oba.StopArrivalDepartureFilterDao
import org.onebusaway.android.database.oba.StopArrivalDepartureFilterRecord
import org.onebusaway.android.database.oba.StopDao
import org.onebusaway.android.database.oba.StopHiddenRouteDao
import org.onebusaway.android.database.oba.StopHiddenRouteRecord
import org.onebusaway.android.database.oba.StopListRow
import org.onebusaway.android.database.oba.StopLocationRow
import org.onebusaway.android.database.oba.StopNamesRow
import org.onebusaway.android.database.oba.StopRecentRow
import org.onebusaway.android.database.oba.StopRecord
import org.onebusaway.android.database.oba.StopUserInfoMapRow
import org.onebusaway.android.database.oba.StopUserInfoRow
import org.onebusaway.android.demo.FakeDemoModeState
import org.onebusaway.android.models.ArrivalData
import org.onebusaway.android.models.FocusedTrip
import org.onebusaway.android.region.FakeRegionRepository
import org.onebusaway.android.testing.FakePreferencesRepository
import org.onebusaway.android.time.ElapsedClock
import org.onebusaway.android.time.ElapsedTime
import org.onebusaway.android.time.ServerTime

/**
 * Tests for [DefaultArrivalsRepository]'s stale-fallback/CAS concurrency against the REAL class
 * (issue #1909) — the single-write [DefaultArrivalsRepository] `LastGood` holder, the
 * fresh-wins-over-stale `compareAndSet`, the elapsed-time re-projection of stale ETAs (#1612), and
 * the `lastLoaded()` trip derivation. The Android edges come in through the [ArrivalsDisplay] /
 * [ElapsedClock] seams; [ArrivalInfo] tolerates a null context, so the display fake below builds
 * real display models with real ETA math on the JVM.
 *
 * The interleaving tests hold the stale-fallback path *between* its `lastGood` read and its CAS by
 * gating the fake [StopDao.userInfo] (a suspension point inside `toData`) — the same
 * [CompletableDeferred] gate technique `ArrivalsViewModelTest` uses one layer up.
 */
class DefaultArrivalsRepositoryTest {

    private companion object {
        const val STOP_ID = "1_100"

        /** A server clock on a whole minute, so the floored-minutes ETA math asserts exactly. */
        const val T0 = 1_200_000_000_000L
    }

    // --- Fakes ------------------------------------------------------------------------------------

    /** Scripted [StopArrivalsDataSource]: answers with [respond] and records each requested window. */
    private class FakeStopArrivalsDataSource : StopArrivalsDataSource {
        val requestedMinutes = mutableListOf<Int>()
        lateinit var respond: (minutesAfter: Int) -> Result<StopArrivals>

        override suspend fun arrivals(stopId: String, minutesAfter: Int): Result<StopArrivals> {
            requestedMinutes.add(minutesAfter)
            return respond(minutesAfter)
        }
    }

    /**
     * A [StopDao] whose [userInfo] — a suspension point on every `toData` — can be gated one-shot:
     * the next call signals [userInfoEntered] and parks on [userInfoGate] until the test releases it,
     * consuming the gate so subsequent (e.g. concurrent fresh-load) calls pass straight through.
     */
    private class FakeStopDao : StopDao {
        val markStopUsedCalls = mutableListOf<String>()

        /** Rows inserted via [upsert] — the branch [StopDao.setFavoriteEnsuringRow] takes when the
         *  stop row is absent (this fake's [getStop] always returns null). */
        val upsertedStops = mutableListOf<StopRecord>()

        @Volatile
        var userInfoGate: CompletableDeferred<Unit>? = null
        val userInfoEntered = CompletableDeferred<Unit>()

        override suspend fun userInfo(stopId: String): StopUserInfoRow? {
            val gate = userInfoGate
            if (gate != null) {
                userInfoGate = null
                userInfoEntered.complete(Unit)
                gate.await()
            }
            return null
        }

        override suspend fun markStopUsed(
            id: String,
            code: String,
            name: String,
            direction: String,
            latitude: Double,
            longitude: Double,
            regionId: Long?,
            now: Long
        ) {
            markStopUsedCalls.add(id)
        }

        override suspend fun setFavorite(stopId: String, favorite: Int) {}
        override suspend fun setUserName(stopId: String, userName: String?) {}
        override fun names(stopId: String): Flow<StopNamesRow?> = flowOf(null)
        override suspend fun userInfoMap(): List<StopUserInfoMapRow> = emptyList()
        override suspend fun location(stopId: String): StopLocationRow? = null
        override suspend fun nameForStop(stopId: String): String? = null
        override suspend fun getStop(stopId: String): StopRecord? = null
        override suspend fun upsert(stop: StopRecord) {
            upsertedStops.add(stop)
        }
        override fun recents(cutoff: Long, regionId: Long?): Flow<List<StopListRow>> = flowOf(emptyList())
        override fun recentsForSearch(cutoff: Long, regionId: Long?): Flow<List<StopRecentRow>> = flowOf(emptyList())
        override fun starredByName(regionId: Long?): Flow<List<StopListRow>> = flowOf(emptyList())
        override fun starredByFrequency(regionId: Long?): Flow<List<StopListRow>> = flowOf(emptyList())
        override fun favoriteStopIds(): Flow<List<String>> = flowOf(emptyList())
        override suspend fun markUnused(stopId: String) {}
        override suspend fun markAllUnused() {}
        override suspend fun clearAllFavorites() {}
    }

    private class FakeServiceAlertDao : ServiceAlertDao {
        override suspend fun insertIfAbsent(row: ServiceAlertRecord) {}
        override fun hideDecisions(): Flow<List<ServiceAlertRecord>> = flowOf(emptyList())
        override suspend fun updateMarkedReadTime(id: String, time: Long) {}
        override suspend fun updateHidden(id: String, hidden: Int) {}
        override suspend fun isHidden(id: String): Boolean = false
        override suspend fun setAllHidden(hidden: Int) {}
    }

    private class FakeRouteFavorites : RouteFavorites {
        override fun favoriteRouteIds(): Flow<Set<String>> = flowOf(emptySet())
        override suspend fun setFavorite(
            routeId: String,
            shortName: String?,
            longName: String?,
            url: String?,
            favorite: Boolean
        ) {}
    }

    /** An in-memory [StopHiddenRouteDao]. Only the abstract queries are faked: the interface's own
     *  `replace` / `adoptLegacyFilter` bodies run over them, so the conversion under test is the real one. */
    private class FakeStopHiddenRouteDao(legacyShown: Map<String, Set<String>> = emptyMap()) : StopHiddenRouteDao {
        val hidden = mutableMapOf<String, MutableSet<String>>()
        val legacy = legacyShown.mapValues { it.value.toMutableSet() }.toMutableMap()
        var legacyReads = 0

        override fun observeHiddenRouteIds(stopId: String): Flow<List<String>> = flowOf(hidden[stopId].orEmpty().toList())
        override suspend fun insert(rows: List<StopHiddenRouteRecord>) {
            rows.forEach { hidden.getOrPut(it.stopId) { mutableSetOf() }.add(it.routeId) }
        }
        override suspend fun clear(stopId: String) {
            hidden.remove(stopId)
        }
        override suspend fun legacyShownRouteIds(stopId: String): List<String> {
            legacyReads++
            return legacy[stopId].orEmpty().toList()
        }
        override suspend fun clearLegacy(stopId: String) {
            legacy.remove(stopId)
        }
    }

    /** An in-memory [StopArrivalDepartureFilterDao]; absent means no filter (both). */
    private class FakeStopArrivalDepartureFilterDao : StopArrivalDepartureFilterDao {
        val filters = mutableMapOf<String, String>()
        private val flows = mutableMapOf<String, kotlinx.coroutines.flow.MutableStateFlow<String?>>()

        override fun observeFilter(stopId: String): Flow<String?> = flows.getOrPut(stopId) { kotlinx.coroutines.flow.MutableStateFlow(null) }

        override suspend fun put(row: StopArrivalDepartureFilterRecord) {
            filters[row.stopId] = row.filter
            flows.getOrPut(row.stopId) { kotlinx.coroutines.flow.MutableStateFlow(null) }.value = row.filter
        }

        override suspend fun clear(stopId: String) {
            filters.remove(stopId)
            flows.getOrPut(stopId) { kotlinx.coroutines.flow.MutableStateFlow(null) }.value = null
        }
    }

    private object NoopImportGate : ImportGate {
        override suspend fun awaitReady() {}
        override fun start() {}
    }

    /**
     * Builds REAL [ArrivalInfo]s with a null context (labels degrade to empty strings; the ETA and
     * prediction math is untouched), and applies the production negative-ETA filter with
     * show-negative-arrivals off — so a stale re-projection observably *drops* an arrival whose time
     * has passed, making the CAS write to the derived map snapshot assertable.
     */
    private class FakeArrivalsDisplay : ArrivalsDisplay {
        override fun convert(
            arrivals: List<ArrivalData>,
            now: ServerTime,
            includeArrivalDepartureInStatusLabel: Boolean
        ): List<ArrivalInfo> = arrivals.map { ArrivalInfo(null, it, now, includeArrivalDepartureInStatusLabel) }
            .filter { it.eta >= 0 }

        override fun stopErrorMessage(code: Int): String = "stop-error-$code"
    }

    /** A manually-advanced monotonic clock, so the stale projection's delta is exact. */
    private class FakeElapsedClock : ElapsedClock {
        private var current = ElapsedTime(100_000L)
        override fun now(): ElapsedTime = current
        fun advance(duration: Duration) {
            current = ElapsedTime(current.ms + duration.inWholeMilliseconds)
        }
    }

    private fun repository(
        dataSource: FakeStopArrivalsDataSource,
        stopDao: FakeStopDao = FakeStopDao(),
        clock: FakeElapsedClock = FakeElapsedClock(),
        demoMode: FakeDemoModeState = FakeDemoModeState(),
        hiddenRoutes: FakeStopHiddenRouteDao = FakeStopHiddenRouteDao(),
        arrivalDepartureFilters: FakeStopArrivalDepartureFilterDao = FakeStopArrivalDepartureFilterDao()
    ) = DefaultArrivalsRepository(
        regionRepository = FakeRegionRepository(),
        stopArrivals = dataSource,
        serviceAlertDao = FakeServiceAlertDao(),
        stopDao = stopDao,
        routeFavorites = FakeRouteFavorites(),
        hiddenRoutes = hiddenRoutes,
        arrivalDepartureFilters = arrivalDepartureFilters,
        importGate = NoopImportGate,
        preferences = FakePreferencesRepository(),
        display = FakeArrivalsDisplay(),
        elapsedClock = clock,
        demoMode = demoMode
    )

    // --- Fixtures ---------------------------------------------------------------------------------

    /** A real [StopArrivals] snapshot (wire fixtures, no Android): one arrival [arrivalAt] on a trip. */
    private fun snapshot(
        currentTime: Long = T0,
        tripId: String = "trip-A",
        shapeId: String = "shape-A",
        arrivalAt: Long = currentTime + 10 * 60_000L,
        hasArrivals: Boolean = true,
        minutesAfter: Int = 65,
        stopRouteIds: List<String> = listOf("route-1")
    ) = StopArrivals(
        data = EntryWithReferences(
            entry = ArrivalsForStop(
                stopId = STOP_ID,
                arrivalsAndDepartures = if (hasArrivals) {
                    listOf(
                        ArrivalDeparture(
                            routeId = "route-1",
                            tripId = tripId,
                            stopId = STOP_ID,
                            stopSequence = 3,
                            scheduledArrivalTime = arrivalAt,
                            scheduledDepartureTime = arrivalAt
                        )
                    )
                } else {
                    emptyList()
                }
            ),
            references = References(
                agencies = listOf(AgencyReference(id = "agency-1", name = "Metro")),
                stops = listOf(
                    StopReference(
                        id = STOP_ID,
                        name = "Pine St & 3rd Ave",
                        lat = 47.61,
                        lon = -122.33,
                        routeIds = stopRouteIds
                    )
                ),
                routes = listOf(RouteReference(id = "route-1", shortName = "5", agencyId = "agency-1")),
                trips = listOf(TripReference(id = tripId, routeId = "route-1", shapeId = shapeId, directionId = "0"))
            )
        ),
        currentTime = currentTime,
        minutesAfter = minutesAfter
    )

    // --- Fresh loads ------------------------------------------------------------------------------

    @Test
    fun `a fresh load publishes a lastLoaded snapshot consistent with the displayed trips`() = runTest {
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { Result.success(snapshot()) }
        val repository = repository(dataSource)
        assertNull(repository.lastLoaded())

        val data = repository.getArrivals(STOP_ID, 65).getOrThrow()

        assertEquals(10L, data.arrivals.single().eta)
        val loaded = repository.lastLoaded()!!
        assertEquals(STOP_ID, loaded.stop?.id)
        assertEquals(listOf("route-1"), loaded.routes?.map { it.id })
        assertTrue(loaded.hasArrivals)
        // The exact displayed trips, derived from the same data the drawer shows.
        assertEquals(
            setOf(FocusedTrip("trip-A", "route-1", "shape-A", null, directionId = 0)),
            loaded.focusedTrips
        )
    }

    @Test
    fun `the empty-window widen loop grows the window until arrivals appear`() = runTest {
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { minutes ->
            Result.success(snapshot(hasArrivals = minutes >= 185, minutesAfter = minutes))
        }
        val repository = repository(dataSource)

        val data = repository.getArrivals(STOP_ID, 65).getOrThrow()

        assertEquals(listOf(65, 125, 185), dataSource.requestedMinutes)
        assertEquals(185, data.minutesAfter)
    }

    @Test
    fun `a failing fetch isn't retried with wider windows`() = runTest {
        // A wider window can't fix a failed request; retrying all the way to a day was a burst of 23 (#2410).
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { Result.failure(ObaApiException(429)) }
        val repository = repository(dataSource)

        repository.getArrivals(STOP_ID, 65)

        assertEquals(listOf(65), dataSource.requestedMinutes)
    }

    @Test
    fun `the stop is recorded once per session, not on every poll`() = runTest {
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { Result.success(snapshot()) }
        val stopDao = FakeStopDao()
        val repository = repository(dataSource, stopDao = stopDao)

        repository.getArrivals(STOP_ID, 65).getOrThrow()
        repository.getArrivals(STOP_ID, 65).getOrThrow()

        assertEquals(listOf(STOP_ID), stopDao.markStopUsedCalls)
    }

    @Test
    fun `the stop's route list and its arrivals' routes together make up the routes it serves`() = runTest {
        val dataSource = FakeStopArrivalsDataSource()
        // route-1 arrives but is missing from the stop's own list; route-2 is listed but not arriving.
        dataSource.respond = { Result.success(snapshot(stopRouteIds = listOf("route-2"))) }

        val data = repository(dataSource).getArrivals(STOP_ID, 65).getOrThrow()

        assertEquals(setOf("route-1", "route-2"), data.stopRouteIds)
    }

    @Test
    fun `a carried-over allow-list filter becomes the stop's hidden routes on its first fresh load`() = runTest {
        // A rider updating straight from 26.1.x showed only route-1 at this stop (#2366).
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { Result.success(snapshot(stopRouteIds = listOf("route-1", "route-2", "route-3"))) }
        val hiddenRoutes = FakeStopHiddenRouteDao(legacyShown = mapOf(STOP_ID to setOf("route-1")))
        val repository = repository(dataSource, hiddenRoutes = hiddenRoutes)

        repository.getArrivals(STOP_ID, 65).getOrThrow()

        assertEquals(setOf("route-2", "route-3"), hiddenRoutes.hidden[STOP_ID])
        assertTrue(hiddenRoutes.legacy.isEmpty())

        // Checked once per session, not on every 60s poll.
        repository.getArrivals(STOP_ID, 65).getOrThrow()
        assertEquals(1, hiddenRoutes.legacyReads)
    }

    @Test
    fun `the demo transit system never converts a rider's carried-over filter`() = runTest {
        // The tour's anchor stop is a real stop id; its fixture routes say nothing about the rider's stop.
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { Result.success(snapshot(stopRouteIds = listOf("route-1", "route-2"))) }
        val hiddenRoutes = FakeStopHiddenRouteDao(legacyShown = mapOf(STOP_ID to setOf("route-9")))
        val repository = repository(dataSource, demoMode = FakeDemoModeState(true), hiddenRoutes = hiddenRoutes)

        repository.getArrivals(STOP_ID, 65).getOrThrow()

        assertEquals(setOf("route-9"), hiddenRoutes.legacy[STOP_ID])
        assertEquals(0, hiddenRoutes.legacyReads)
    }

    @Test
    fun `a stale fallback doesn't convert a carried-over filter`() = runTest {
        // The stale path has no fresh route list to convert against; the next fresh load does it.
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { Result.failure(IOException("down")) }
        val hiddenRoutes = FakeStopHiddenRouteDao(legacyShown = mapOf(STOP_ID to setOf("route-1")))
        val repository = repository(dataSource, hiddenRoutes = hiddenRoutes)

        repository.getArrivals(STOP_ID, 65)

        assertEquals(0, hiddenRoutes.legacyReads)
    }

    @Test
    fun `a stop viewed on the demo transit system is not recorded in the rider's recents`() = runTest {
        // The scripted tour (#2164) focuses the demo system's anchor stop through the ordinary reveal
        // path, which lands in recordStop. Recording it would file a Seattle stop under whatever region
        // the rider is actually in — top of their Recent stops, and a 404 when they tap it.
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { Result.success(snapshot()) }
        val stopDao = FakeStopDao()
        val repository = repository(dataSource, stopDao = stopDao, demoMode = FakeDemoModeState(true))

        repository.getArrivals(STOP_ID, 65).getOrThrow()

        assertEquals(emptyList<String>(), stopDao.markStopUsedCalls)
    }

    @Test
    fun `a demo load does not consume the session's one recording`() = runTest {
        // The once-per-session latch has to track the write, not the attempt: a load the demo system
        // answered records nothing, so the first real load afterwards still owes a Recent-stops entry.
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { Result.success(snapshot()) }
        val stopDao = FakeStopDao()
        val demoMode = FakeDemoModeState(true)
        val repository = repository(dataSource, stopDao = stopDao, demoMode = demoMode)

        repository.getArrivals(STOP_ID, 65).getOrThrow()
        demoMode.set(false)
        repository.getArrivals(STOP_ID, 65).getOrThrow()

        assertEquals(listOf(STOP_ID), stopDao.markStopUsedCalls)
    }

    @Test
    fun `the arrivals departures filter is stored per stop and clearing it returns both`() = runTest {
        val arrivalDepartureFilters = FakeStopArrivalDepartureFilterDao()
        val repository = repository(FakeStopArrivalsDataSource(), arrivalDepartureFilters = arrivalDepartureFilters)

        assertEquals(ArrivalDepartureFilter.BOTH, repository.arrivalDepartureFilter(STOP_ID).first())

        repository.setArrivalDepartureFilter(STOP_ID, ArrivalDepartureFilter.DEPARTURES)

        assertEquals("DEPARTURES", arrivalDepartureFilters.filters[STOP_ID])
        assertEquals(ArrivalDepartureFilter.DEPARTURES, repository.arrivalDepartureFilter(STOP_ID).first())

        repository.setArrivalDepartureFilter(STOP_ID, ArrivalDepartureFilter.BOTH)

        assertNull(arrivalDepartureFilters.filters[STOP_ID])
        assertEquals(ArrivalDepartureFilter.BOTH, repository.arrivalDepartureFilter(STOP_ID).first())
    }

    // --- The stale-fallback path ------------------------------------------------------------------

    @Test
    fun `a failed refresh with no prior data fails with the display error message`() = runTest {
        val dataSource = FakeStopArrivalsDataSource()
        dataSource.respond = { Result.failure(ObaApiException(404)) }
        val repository = repository(dataSource)

        val result = repository.getArrivals(STOP_ID, 65)

        assertEquals("stop-error-404", result.exceptionOrNull()!!.message)
        assertNull(repository.lastLoaded())
    }

    @Test
    fun `a failed refresh serves the stale snapshot with ETAs projected forward by elapsed device time`() = runTest {
        val dataSource = FakeStopArrivalsDataSource()
        val clock = FakeElapsedClock()
        val repository = repository(dataSource, clock = clock)
        dataSource.respond = { Result.success(snapshot()) }
        // Arrival 10 minutes out at load time.
        assertEquals(10L, repository.getArrivals(STOP_ID, 65).getOrThrow().arrivals.single().eta)

        // 4 minutes of device time pass, then the refresh fails.
        clock.advance(4.minutes)
        dataSource.respond = { Result.failure(IOException("down")) }
        val stale = repository.getArrivals(STOP_ID, 65).getOrThrow()

        assertTrue(stale.isStale)
        // The last good server clock projected forward by exactly the elapsed device time (#1612).
        assertEquals(6L, stale.arrivals.single().eta)
        // The footnote window still names the boundary of the (old) data actually shown.
        assertEquals(ServerTime(T0) + 65.minutes, stale.windowEnd)
    }

    @Test
    fun `an uncontended stale re-projection refreshes the derived map snapshot`() = runTest {
        val dataSource = FakeStopArrivalsDataSource()
        val clock = FakeElapsedClock()
        val repository = repository(dataSource, clock = clock)
        dataSource.respond = { Result.success(snapshot()) }
        repository.getArrivals(STOP_ID, 65).getOrThrow()
        assertEquals(1, repository.lastLoaded()!!.focusedTrips.size)

        // The 10-minute arrival's time passes; the re-projection drops it (negative ETA), so the
        // CAS-published refresh of [loaded] must show the focused trip gone.
        clock.advance(11.minutes)
        dataSource.respond = { Result.failure(IOException("down")) }
        val stale = repository.getArrivals(STOP_ID, 65).getOrThrow()

        assertTrue(stale.isStale)
        assertTrue(stale.arrivals.isEmpty())
        val loaded = repository.lastLoaded()!!
        assertTrue(loaded.focusedTrips.isEmpty())
        // The rest of the holder is the same last good snapshot, unrolled.
        assertEquals(STOP_ID, loaded.stop?.id)
        assertTrue(loaded.hasArrivals)
    }

    @Test
    fun `a stale re-projection cannot roll back a concurrently published fresh load`() = runTest {
        val dataSource = FakeStopArrivalsDataSource()
        val stopDao = FakeStopDao()
        val repository = repository(dataSource, stopDao = stopDao)
        dataSource.respond = { Result.success(snapshot(tripId = "trip-A", shapeId = "shape-A")) }
        repository.getArrivals(STOP_ID, 65).getOrThrow()

        // Park the next load — a failing refresh, i.e. the stale-fallback path — inside toData,
        // after it has read the lastGood holder but before its compareAndSet.
        val gate = CompletableDeferred<Unit>()
        stopDao.userInfoGate = gate
        dataSource.respond = { Result.failure(IOException("down")) }
        val staleLoad = async(Dispatchers.Default) { repository.getArrivals(STOP_ID, 65) }
        stopDao.userInfoEntered.await()

        // While it is parked, a fresh load lands and publishes trip-B unconditionally.
        dataSource.respond = { Result.success(snapshot(tripId = "trip-B", shapeId = "shape-B")) }
        repository.getArrivals(STOP_ID, 65).getOrThrow()
        val freshTrips = setOf(FocusedTrip("trip-B", "route-1", "shape-B", null, directionId = 0))
        assertEquals(freshTrips, repository.lastLoaded()!!.focusedTrips)

        // Release the stale path: its CAS must lose, leaving the fresh holder standing.
        gate.complete(Unit)
        val stale = staleLoad.await().getOrThrow()

        // The caller still gets the stale-projected data (of the OLD snapshot it read)...
        assertTrue(stale.isStale)
        assertEquals("trip-A", stale.arrivals.single().tripId)
        // ...but the published holder is NOT rolled back to it.
        assertEquals(freshTrips, repository.lastLoaded()!!.focusedTrips)
    }
}
