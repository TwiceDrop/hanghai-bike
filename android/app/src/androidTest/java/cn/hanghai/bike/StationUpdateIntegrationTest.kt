package cn.hanghai.bike

import android.app.job.JobInfo
import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.net.URI
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class StationUpdateIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val name = "check-${UUID.randomUUID()}"
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val data = StationDataAccess(context, name)
    private val base = data.revision().baseId
    private val first = instrumentation.context.assets.open("station-updates/delta.json").use { it.readBytes() }
    private val primary = URI("https://primary.example/stations/")
    private val mirror = URI("https://backup.example/catalog/")
    private val files = mutableMapOf("one.json" to first)
    private val requests = mutableListOf<URI>()
    private var time = 100_000L

    init {
        val second = JSONObject(first.decodeToString()).put("from_version", 1).put("to_version", 2)
        val moved = second.getJSONArray("changes").getJSONObject(1)
        moved.getJSONObject("station").put("name", "第二版新站名")
        second.put("changes", JSONArray().put(moved))
        files["two.json"] = second.toString().encodeToByteArray()
        val full = JSONObject(first.decodeToString()).put("from_version", JSONObject.NULL)
            .put("to_version", 2).put("kind", "snapshot")
        full.getJSONArray("changes").put(1, moved)
        files["snapshot.json"] = full.toString().encodeToByteArray()
        publish()
    }

    private fun publish(latest: Int = 2, gap: Boolean = false, baseId: String = base) {
        fun ref(path: String, to: Int, from: Int?): JSONObject {
            val payload = files.getValue(path)
            return JSONObject().put("path", path).put("to_version", to).put("bytes", payload.size)
                .put("sha256", stationBaseId(payload.inputStream())).also {
                    if (from != null) it.put("from_version", from)
                }
        }
        val deltas = JSONArray()
        if (!gap) deltas.put(ref("one.json", 1, 0))
        if (latest == 2) deltas.put(ref("two.json", 2, 1))
        files["manifest.json"] = JSONObject().put("schema_version", 1).put("base_id", baseId)
            .put("latest_version", latest).put("published_at", "2026-12-02T00:00:00Z")
            .put("deltas", deltas).put("snapshot", if (latest == 2) ref("snapshot.json", 2, null) else JSONObject.NULL)
            .toString().encodeToByteArray()
    }

    private fun serve(url: URI, limit: Int): ByteArray {
        requests += url
        assertEquals(base, url.path.substringBeforeLast('/').substringAfterLast('/'))
        return files[url.path.substringAfterLast('/')]?.also { assertTrue(it.size <= limit) }
            ?: throw IOException("offline")
    }

    private fun client(roots: List<URI> = listOf(primary), fetch: (URI, Int) -> ByteArray = ::serve) =
        StationUpdateClient(data, prefs, roots, fetch) { time }

    @After fun close() {
        data.close()
        context.deleteDatabase(name)
        prefs.edit().clear().commit()
    }

    @Test fun configuredSourceRequestsManifestInTheMainRepositoryPagesTree() = runBlocking {
        val sources = context.resources.getStringArray(R.array.station_update_sources).map(::URI)
        publish(latest = 0, gap = true)
        val client = client(sources)
        assertEquals(StationCheckResult.Current, client.check(force = true).result)
        assertEquals(
            listOf(URI("https://twicedrop.github.io/hanghai-bike/stations/$base/manifest.json")),
            requests,
        )
    }

    @Test fun coldJobCommitsConsecutiveDeltasAndTheNextHomeSeesTheDiskVersion() = runBlocking {
        val client = client()
        assertEquals(StationCheckResult.Updated, client.check().result)
        assertNull(data.home)
        assertEquals(listOf("manifest.json", "one.json", "two.json"), requests.map { it.path.substringAfterLast('/') })
        assertEquals(2L, data.revision().version)
        assertEquals(time, client.status.value.lastSuccess)
        assertEquals("第二版新站名", data.loadHome().stations.snapshots.value.catalog.byId.getValue("hz:101").name)

        val reopened = StationDataAccess(context, name)
        try {
            assertEquals(2L, reopened.loadHome().stations.snapshots.value.version)
        } finally {
            reopened.close()
        }
        time++
        val nextRun = client()
        assertEquals(time - 1, nextRun.check().lastSuccess)
        assertEquals(3, requests.size)
        assertEquals(StationCheckResult.Current, nextRun.check(force = true).result)
        assertEquals(4, requests.size)
        time += stationCheckInterval
        assertEquals(time, nextRun.check().lastSuccess)
        assertEquals(5, requests.size)
    }

    @Test fun missingDeltaUsesFullSnapshotAndRetainsRetirements() = runBlocking {
        publish(gap = true)
        assertEquals(StationCheckResult.Updated, client().check().result)
        assertEquals(listOf("manifest.json", "snapshot.json"), requests.map { it.path.substringAfterLast('/') })
        val live = data.loadHome().stations.snapshots.value
        assertEquals(2L, live.version)
        assertTrue(live.catalog.byId.getValue("hz:107").inactive)
        assertEquals("第二版新站名", live.catalog.byId.getValue("hz:101").name)
    }

    @Test fun wrongBaseOrBadDigestLeavesBothDiskAndHomeAtV0() = runBlocking {
        val live = data.loadHome().stations.snapshots
        val original = live.value
        val client = client()
        publish(baseId = "0".repeat(64))
        assertEquals(StationCheckResult.Invalid, client.check(force = true).result)
        assertEquals(1, requests.size)
        publish()
        files["one.json"] = first.copyOf().also { it[0] = 0 }
        assertEquals(StationCheckResult.Invalid, client.check(force = true).result)
        assertSame(original, live.value)
        assertEquals(0L, data.revision().version)
        assertEquals(0L, client.status.value.lastSuccess)
    }

    @Test fun interruptionBetweenPackagesResumesAtLastCommittedVersion() = runBlocking {
        var offline = true
        val client = client { url, limit ->
            if (offline && url.path.endsWith("two.json")) throw IOException("connection lost")
            serve(url, limit)
        }
        assertEquals(StationCheckResult.Unavailable, client.check().result)
        assertEquals(1L, data.revision().version)
        assertEquals(0L, client.status.value.lastSuccess)
        offline = false
        requests.clear()
        time++
        assertEquals(StationCheckResult.Updated, client.check(force = true).result)
        assertEquals(listOf("manifest.json", "two.json"), requests.map { it.path.substringAfterLast('/') })
        assertEquals(time, client.status.value.lastSuccess)
        assertEquals(2L, data.revision().version)
    }

    @Test fun primaryTimeoutUsesConfiguredMirrorAndPackagesStayBoundToItsManifest() = runBlocking {
        val attempts = mutableListOf<String>()
        val client = client(listOf(primary, mirror)) { url, limit ->
            attempts += url.host
            if (url.host == primary.host) throw IOException("primary timeout")
            serve(url, limit)
        }
        assertEquals(StationCheckResult.Updated, client.check().result)
        assertEquals(listOf(primary.host, mirror.host, mirror.host, mirror.host), attempts)
        assertEquals(2L, data.revision().version)
    }

    @Test fun stoppedJobReleasesManualWaiterToResumeFromTheCommittedDelta() = runBlocking {
        val downloading = CountDownLatch(1)
        val stop = CountDownLatch(1)
        var firstAttempt = true
        val client = client { url, limit ->
            if (firstAttempt && url.path.endsWith("two.json")) {
                firstAttempt = false
                downloading.countDown()
                check(stop.await(15, TimeUnit.SECONDS))
            }
            serve(url, limit)
        }
        val job = async(start = CoroutineStart.UNDISPATCHED) { client.check() }
        try {
            assertTrue(downloading.await(10, TimeUnit.SECONDS))
            assertEquals(1L, data.revision().version)
            val manual = async(start = CoroutineStart.UNDISPATCHED) { client.check(force = true) }
            job.cancelAndJoin()
            assertEquals(StationCheckResult.Updated, manual.await().result)
            assertFalse(client.status.value.checking)
            assertEquals(2L, data.revision().version)
            assertEquals(listOf("manifest.json", "one.json", "manifest.json", "two.json"),
                requests.map { it.path.substringAfterLast('/') })
        } finally {
            stop.countDown()
        }
    }

    @Suppress("DEPRECATION")
    @Test fun systemJobIsDailyNetworkConstrainedAndSurvivesReboot() {
        val info = StationUpdateJob.periodicJob(context)
        assertEquals(StationUpdateJob::class.java.name, info.service.className)
        assertTrue(info.isPeriodic)
        assertEquals(TimeUnit.DAYS.toMillis(1), info.intervalMillis)
        assertEquals(JobInfo.NETWORK_TYPE_ANY, info.networkType)
        assertTrue(info.isPersisted)
    }

    @Test fun simultaneousManualAndPeriodicChecksShareOneDownloadAcrossHomeStartup() = runBlocking {
        publish(latest = 1)
        val downloading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val client = client { url, limit ->
            if (url.path.endsWith("one.json")) {
                downloading.countDown()
                check(release.await(30, TimeUnit.SECONDS))
            }
            serve(url, limit)
        }
        val job = async(start = CoroutineStart.UNDISPATCHED) { client.check() }
        try {
            assertTrue(downloading.await(10, TimeUnit.SECONDS))
            assertTrue(client.status.value.checking)
            assertNull(data.home)
            val manual = async(start = CoroutineStart.UNDISPATCHED) { client.check(force = true) }
            val home = data.loadHome()
            val snapshots = home.stations.snapshots
            val old = home.forStations(snapshots.value)
            val catalog = old.snapshot.catalog
            val trip = old.planner.plan(catalog.byId.getValue("hz:105").asPlace(), catalog.byId.getValue("hz:101").asPlace())
            val results = HomePlanResults(old.snapshot.revision) { snapshots.value.revision }
            results.publish { plans[trip.fare] = trip }
            val relay = HomeTripSession().apply { pin(old, trip, results) }
            val ride = trip.legs.indexOfFirst { it.mode == TravelMode.Ride }
            val timer = RideTimerSnapshot(1234, 5678, 55, targetStation = trip.legs[ride].to.name)
            val bound = BoundRentalRelay(trip.fare, trip.relayRouteKey(), RentalRelay(timer.startedElapsedMs, ride, emptyList()))

            release.countDown()
            assertEquals(StationCheckResult.Updated, manual.await().result)
            assertEquals(manual.await(), job.await())
            assertEquals(2, requests.size)
            assertEquals(1L, snapshots.value.version)
            val pinned = relay.pinned!!
            assertSame(old, pinned.stations)
            assertSame(trip, pinned.results.plans[trip.fare])
            assertFalse(results.publish { error = "late v0" })
            assertTrue(syncRentalRelay(bound, timer, true, trip, RelayProgress(activeLeg = ride)) is RentalSyncResult.Active)
            assertNotEquals(trip.destination.point, snapshots.value.resolve(trip.destination).point)
        } finally {
            release.countDown()
        }
    }
}
