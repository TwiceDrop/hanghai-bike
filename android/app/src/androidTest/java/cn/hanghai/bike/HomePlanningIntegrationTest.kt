package cn.hanghai.bike

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class HomePlanningIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val name = "home-trip-${UUID.randomUUID()}"
    private val base = Catalog.load(context.assets)
    private val store = StationOverlayStore(context, base.byId.keys, name)
    private val repository = StationRepository(base, store)
    private val data = BikeData(context, repository)
    private val live get() = repository.snapshots.value
    private val here = base.byId.getValue("hz:105").asPlace()
    private val oldDestination = base.byId.getValue("hz:101").asPlace()
    private val retired = base.byId.getValue("hz:107").asPlace()

    private fun update() {
        fun asset(file: String) = instrumentation.context.assets.open("station-updates/$file").use { it.readBytes() }
        assertTrue(repository.apply(StationUpdates.manifest(asset("manifest.json")), "delta.json", asset("delta.json")))
    }

    @After fun close() {
        store.close()
        context.deleteDatabase(name)
    }

    @Test fun lateFareAndFailureCannotPublishAfterNewTripVersion() = runBlocking {
        val v0 = HomePlanResults(live.revision) { live.revision }
        val oldTrip = data.forStations(live).planner.plan(here, oldDestination)
        val release = CompletableDeferred<Unit>()
        val lateFare = async(start = CoroutineStart.UNDISPATCHED) {
            release.await()
            v0.publish { plans[2] = oldTrip.copy(fare = 2) }
        }
        val lateFailure = async(start = CoroutineStart.UNDISPATCHED) {
            release.await()
            v0.publish {
                failures[3] = "v0"
                error = "v0"
                prices = listOf(0, 3)
            }
        }
        update()
        // The repository has advanced, even before the screen collects its next value.
        assertFalse(v0.publish { error = "late base" })
        val v1 = HomePlanResults(live.revision) { live.revision }
        val newTrip = data.forStations(live).planner.plan(here, oldDestination)
        assertTrue(v1.publish { plans[2] = newTrip.copy(fare = 2) })
        release.complete(Unit)
        assertFalse(lateFare.await())
        assertFalse(lateFailure.await())
        assertTrue(v0.plans.isEmpty() && v0.failures.isEmpty())
        assertNull(v0.error)
        assertEquals(listOf(0), v0.prices)
        assertEquals(live.resolve(oldDestination), v1.plans.getValue(2).destination)
        assertNotEquals(oldDestination.point, newTrip.destination.point)
        assertTrue(v1.failures.isEmpty())
    }

    @Test fun paidRailStillUsesThisEditionWhenTheFreeTransferIsClosed() {
        val closure = StationSnapshot(base, StoredStationOverlay(live.baseId, StationOverlayVersion(2),
            listOf(StationChange(base.transfer.first.id, null))))
        val planner = data.forStations(closure).planner
        val rail = data.railway
        val origin = rail.stations.first { it.name == "临平南高铁站" }
        val end = rail.stations.first { it.name == "浙大国际校区" }
        val fares = rail.tripFares(origin, end)
        assertThrows(NoOutdoorRoute::class.java) { planner.plan(origin, end) }
        val paid = rail.FarePlanner(origin, end, RentalTiming(), planner, closure.catalog, fares, emptySet(), null)
            .plan(fares.last())
        assertEquals(end, paid.destination)
        assertTrue(paid.legs.any { it.mode == TravelMode.Rail })
        assertTrue(paid.legs.none { it.from.stationId == base.transfer.first.id || it.to.stationId == base.transfer.first.id })
    }

    @Test fun activeRelayPinsItsRouteUntilReplanWhileTheMapAndImportsMove() {
        val session = HomeTripSession()
        val previous = data.forStations(live)
        val trip = previous.planner.plan(here, oldDestination)
        val baseMap = previous.map
        val roads = data.roads
        val walks = data.walks
        val trains = data.railway
        val ride = trip.legs.indexOfFirst { it.mode == TravelMode.Ride }
        assertTrue(ride >= 0)
        val originalResults = HomePlanResults(live.revision) { live.revision }
        originalResults.publish { plans[trip.fare] = trip }
        session.pin(previous, trip, originalResults)
        val progress = RelayProgress(activeLeg = ride)
        val timer = RideTimerSnapshot(1234, 5678, 55, targetStation = trip.legs[ride].to.name)
        val bound = BoundRentalRelay(trip.fare, trip.relayRouteKey(), RentalRelay(timer.startedElapsedMs, ride, emptyList()))
        update()
        val latest = data.forStations(live)
        val pinned = session.pinned!!
        assertSame(previous, pinned.stations)
        assertEquals(previous.snapshot.revision, pinned.stations.snapshot.revision)
        assertFalse(pinned.results.publish { failures[2] = "late v0" })
        assertSame(trip, pinned.results.plans[trip.fare])
        assertEquals(oldDestination, pinned.destination)
        val owner = pinned.results.plans.getValue(trip.fare)
        assertEquals(trip.relayRouteKey(), owner.relayRouteKey())
        assertTrue(syncRentalRelay(bound, timer, true, owner, progress) is RentalSyncResult.Active)
        assertSame(roads, data.roads)
        assertSame(walks, data.walks)
        assertSame(trains, data.railway)
        assertSame(baseMap, data.map)
        assertNotSame(previous.planner, latest.planner)
        assertEquals(oldDestination.name, previous.map.nameAt(oldDestination.point))
        assertNotEquals(oldDestination.name, latest.map.nameAt(oldDestination.point))

        session.replan()
        assertNull(session.pinned)
        val moved = latest.planner.plan(here, oldDestination)
        assertEquals(GeoPoint(120.330322, 30.302218), moved.destination.point)
        assertEquals(moved.destination, moved.returnStation.asPlace())
        val detached = latest.planner.plan(here, retired)
        assertEquals(retired.copy(stationId = null), detached.destination)
        assertNotEquals(retired.stationId, detached.returnStation.id)
        assertEquals(TravelMode.Walk, detached.legs.last().mode)
        assertEquals(retired.point, detached.legs.last().to.point)

        val isolated = object : ContextWrapper(context) {
            override fun getSharedPreferences(key: String, mode: Int) = super.getSharedPreferences(name, mode)
        }
        try {
            val history = ImportedShops(isolated)
            history.remember(oldDestination)
            history.remember(retired)
            val expected = listOf(detached.destination, moved.destination)
            assertEquals(expected, history.rebind(live))
            assertEquals(expected, ImportedShops(isolated).all())
            assertEquals(listOf(detached.destination), history.remove(moved.destination))
        } finally {
            context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
