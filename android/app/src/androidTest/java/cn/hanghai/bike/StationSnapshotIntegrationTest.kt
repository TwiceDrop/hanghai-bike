package cn.hanghai.bike

import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class StationSnapshotIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dbName = "test-snapshot-${UUID.randomUUID()}.sqlite"
    private val base = Catalog.load(context.assets)
    private val store = StationOverlayStore(context, base.byId.keys, dbName)
    private val repository = StationRepository(base, store)
    private val addedId = "hz:ugc:00000000-0000-4000-8000-000000000001"
    private val original = repository.snapshots.value

    private fun fixture(name: String) =
        instrumentation.context.assets.open("station-updates/$name").use { it.readBytes() }

    @Before fun applyFixture() {
        val manifest = StationUpdates.manifest(fixture("manifest.json"))
        val payload = fixture("delta.json")
        assertTrue(repository.apply(manifest, "delta.json", payload))
        val published = repository.snapshots.value
        assertFalse(repository.apply(manifest, "delta.json", payload))
        assertSame(published, repository.snapshots.value)
    }

    @After fun close() {
        store.close()
        context.deleteDatabase(dbName)
    }

    @Test fun searchAndMapUseTheSameCommittedCoordinates() = runBlocking {
        val updated = repository.snapshots.value
        val city = CityMap.open(context)
        val map = city.withStations(updated)
        val moved = updated.catalog.byId.getValue("hz:101")
        val old = base.byId.getValue(moved.id)
        val retired = base.byId.getValue("hz:107")
        val added = updated.catalog.byId.getValue(addedId)
        fun here(p: GeoPoint) = GeoBounds(p.lon - .00001, p.lat - .00001, p.lon + .00001, p.lat + .00001)
        suspend fun ids(query: String, cityName: String) = map.search(query, added.point, cityName).map { it.place.stationId }
        for (q in listOf(added.name, "杭州下沙验收站", "990001", "验收东门", "xiashayanshouzhan", "xsysz")) {
            assertTrue(q, addedId in ids(q, "杭州"))
            assertFalse(q, addedId in ids(q, "海宁"))
        }
        assertEquals(listOf(moved.asPlace()), map.search(moved.name, old.point, "杭州")
            .map { it.place }.filter { it.stationId == moved.id })
        assertFalse(retired.id in ids(retired.name, "杭州"))
        for (station in listOf(old, retired)) {
            assertTrue(city.labels(here(station.point), 10).any { it.place.stationId == station.id })
            assertFalse(map.labels(here(station.point), 10).any { it.place.stationId == station.id })
            assertNotEquals(station.name, map.nameAt(station.point))
        }
        // In this box the archived top label is hz:107; the next eligible row is an OSM street.
        val (x, y) = retired.point
        val box = GeoBounds(x - .00025, y - .00025, x + .00025, y + .00025)
        assertEquals(retired.id, city.labels(box, 1).single().place.stationId)
        assertEquals("4号大街", map.labels(box, 1).single().place.name)
        for (station in listOf(moved, added)) {
            assertEquals(station.asPlace(), map.search("", station.point, "杭州").first().place)
            assertTrue(map.labels(here(station.point), 10).any { it.place == station.asPlace() })
            assertEquals(station.name, map.nameAt(station.point))
        }
        assertFalse(map.search("", retired.point, "全部").any { it.place.stationId == retired.id })
        assertTrue(city.withStations(original).search(retired.name, retired.point, "杭州").any { it.place.stationId == retired.id })
    }

    @Test fun restoredSnapshotFeedsNearbyRentalAndDirectRouting() {
        val updated = StationRepository(base, store).snapshots.value
        assertEquals(original.baseId, updated.baseId)
        assertEquals(0L, original.version)
        assertEquals(1L, updated.version)
        assertEquals(original.overview.hangzhou, updated.overview.hangzhou)
        val catalog = updated.catalog
        val roads = RoadNetwork.load(context)
        val bikes = Planner(catalog, roads)
        val journeys = JourneyPlanner(catalog, bikes, WalkNetwork.load(context))
        val retired = base.byId.getValue("hz:107")
        val added = catalog.byId.getValue(addedId)
        val moved = catalog.byId.getValue("hz:101")
        assertFalse(bikes.outdoorStations.any { it.id == retired.id })
        assertThrows(IllegalStateException::class.java) { bikes.plan(added, retired, allowEstimates = true) }
        assertEquals(moved, bikes.plan(added, base.byId.getValue(moved.id), allowEstimates = true).destination)
        val near = journeys.nearbyStations(retired.point)
        assertTrue(near.isNotEmpty())
        assertFalse(near.any { it.station.id == retired.id })
        val trip = journeys.plan(added.asPlace(), moved.asPlace())
        assertEquals(added.asPlace(), trip.legs.first { it.mode == TravelMode.Ride }.from)
        assertEquals(moved, trip.returnStation)
        assertNotEquals(retired.id, journeys.plan(retired.asPlace(), retired.asPlace()).returnStation.id)

        val closure = StationSnapshot(base, StoredStationOverlay(updated.baseId, StationOverlayVersion(2),
            listOf(StationChange(base.transfer.first.id, null))))
        val closed = Planner(closure.catalog, roads)
        assertThrows(NoOutdoorRoute::class.java) {
            closed.plan(base.example.first, base.example.second, allowEstimates = true)
        }
        assertTrue(closed.plan(base.byId.getValue("hz:101"), retired, allowEstimates = true).legs.isNotEmpty())
    }
}
