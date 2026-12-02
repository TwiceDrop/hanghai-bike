package cn.hanghai.bike

import android.database.sqlite.SQLiteException
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class StationOverlayIntegrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val name = "test-overlay-${UUID.randomUUID()}.sqlite"
    private val ids by lazy { Catalog.load(context.assets).byId.keys }
    private lateinit var store: StationOverlayStore
    private lateinit var manifest: StationManifest
    private lateinit var delta: ByteArray

    @Before fun open() {
        store = StationOverlayStore(context, ids, name)
        fun fixture(file: String) =
            instrumentation.context.assets.open("station-updates/$file").use { it.readBytes() }
        manifest = StationUpdates.manifest(fixture("manifest.json"))
        delta = fixture("delta.json")
    }

    @After fun close() {
        store.close()
        context.deleteDatabase(name)
    }

    private fun importEdited(payload: ByteArray, snapshot: Boolean = false): Boolean {
        val ref = manifest.deltas.single().copy(
            sha256 = stationBaseId(payload.inputStream()), bytes = payload.size.toLong(),
            fromVersion = if (snapshot) null else 0, toVersion = if (snapshot) 3 else 1,
        )
        val index = if (snapshot) manifest.copy(latestVersion = 3, deltas = emptyList(), snapshot = ref)
                    else manifest.copy(deltas = listOf(ref))
        return store.apply(index, ref.path, payload)
    }

    @Test fun persistsNewMovedAndRetiredRowsAndReopensIdempotently() {
        assertEquals(StationOverlayVersion(), store.load().state)
        assertTrue(store.apply(manifest, "delta.json", delta))
        val loaded = store.load()
        assertEquals(1L, loaded.state.version)
        assertEquals(manifest.deltas.single().sha256, loaded.state.lastDigest)
        val changes = loaded.changes.associateBy { it.id }
        assertEquals(3, changes.size)
        val added = changes.getValue("hz:ugc:00000000-0000-4000-8000-000000000001").station!!
        assertEquals("990001", added.number)
        assertEquals(listOf("验收东门"), added.aliases)
        assertEquals(12, added.dockCount)
        assertEquals("2026-12-01", added.sourceDate.toString())
        val moved = changes.getValue("hz:101").station!!
        assertEquals(1_203_303_220, moved.lonE7)
        assertEquals(303_022_180, moved.latE7)
        assertNull(moved.sourceDate)
        assertNull(moved.dockCount)
        assertNull(moved.number)
        assertNull(changes.getValue("hz:107").station)
        store.close()
        store = StationOverlayStore(context, ids, name)
        assertFalse(store.apply(manifest, "delta.json", delta))
        assertEquals(loaded, store.load())
    }

    @Test fun malformedOrMismatchedPackagesLeaveTheDatabaseUntouched() {
        val initial = store.load()
        val good = delta.decodeToString()
        val movedJson = """"lon_e7": 1203303220"""
        val invalid = listOf(
            good.replace(movedJson, """"lon_e7": "1203303220""""),
            good.replace(movedJson, """"lon_e7": 1203303220.5"""),
            good.replace(movedJson, """"lon_e7": 1230000000"""),
            good.replace(movedJson, """"lon_e7": 1, "lon_e7": 1203303220"""),
            good.replace("hz:107", "hz:101"),
            good.replace("hz:107", "hn:500000317"),
            good.replace("hz:107", "hz:999999999"),
            good.replace("2026-12-01", "2026-02-31"),
            good.replace(""""number": null,""", ""),
            good.replace(""""to_version": 1""", """"to_version": 2"""),
            good.replace(store.baseId, "0".repeat(64)),
            good + "{}",
        )
        for (text in invalid) {
            assertNotEquals(good, text)
            assertThrows(Exception::class.java) { importEdited(text.encodeToByteArray()) }
        }
        assertThrows(Exception::class.java) { importEdited(byteArrayOf(0xff.toByte())) }
        assertThrows(IllegalArgumentException::class.java) { store.apply(manifest, "delta.json", delta + 32.toByte()) }
        assertThrows(IllegalArgumentException::class.java) {
            store.apply(manifest.copy(baseId = "0".repeat(64)), "delta.json", delta)
        }
        assertEquals(initial, store.load())
    }

    @Test fun snapshotReplacesOnlyThisBaseAndCannotRollBack() {
        store.apply(manifest, "delta.json", delta)
        store.writableDatabase.execSQL(
            """INSERT INTO station_override(base_id,station_id,op,changed_version)
               VALUES('other-base','hz:107','retire',1)"""
        )
        val payload = JSONObject(delta.decodeToString())
            .put("from_version", JSONObject.NULL).put("to_version", 3).put("kind", "snapshot")
            .put("changes", JSONArray().put(JSONObject().put("station_id", "hz:101").put("op", "retire")))
            .toString().encodeToByteArray()
        assertTrue(importEdited(payload, snapshot = true))
        assertFalse(importEdited(payload, snapshot = true))
        val loaded = store.load()
        assertEquals(3L, loaded.state.version)
        assertEquals(listOf(StationChange("hz:101", null)), loaded.changes)
        assertThrows(IllegalArgumentException::class.java) { store.apply(manifest, "delta.json", delta) }
        store.readableDatabase.rawQuery("SELECT COUNT(*) FROM station_override WHERE base_id='other-base'", null).use {
            it.moveToFirst()
            assertEquals(1, it.getInt(0))
        }
    }

    @Test fun aHigherVersionCanReopenARetiredStationWithALeadingZeroNumber() {
        store.apply(manifest, "delta.json", delta)
        val next = JSONObject(delta.decodeToString())
        val change = next.getJSONArray("changes").getJSONObject(1).put("station_id", "hz:107")
        change.getJSONObject("station").put("number", "00107")
        val payload = next.put("from_version", 1).put("to_version", 2)
            .put("changes", JSONArray().put(change)).toString().encodeToByteArray()
        val ref = manifest.deltas.single().copy(
            fromVersion = 1, toVersion = 2, bytes = payload.size.toLong(),
            sha256 = stationBaseId(payload.inputStream()),
        )
        assertTrue(store.apply(manifest.copy(latestVersion = 2, deltas = listOf(ref)), ref.path, payload))
        val loaded = store.load()
        assertEquals(2L, loaded.state.version)
        assertEquals("00107", loaded.changes.single { it.id == "hz:107" }.station!!.number)
        assertEquals(3, loaded.changes.size)
    }

    @Test fun parsesFullSnapshotDescriptorAndRejectsUnsupportedManifestSchema() {
        val index = JSONObject(
            instrumentation.context.assets.open("station-updates/manifest.json")
                .bufferedReader().use { it.readText() }
        )
        val full = JSONObject(index.getJSONArray("deltas").getJSONObject(0).toString())
        full.remove("from_version")
        index.put("snapshot", full.put("path", "full.json"))
        val parsed = StationUpdates.manifest(index.toString().encodeToByteArray())
        assertEquals(1L, parsed.file("full.json").toVersion)
        assertNull(parsed.file("full.json").fromVersion)
        index.put("schema_version", 2)
        assertThrows(IllegalArgumentException::class.java) {
            StationUpdates.manifest(index.toString().encodeToByteArray())
        }
    }

    @Test fun sqlFailureMidwayRollsBackRowsAndVersion() {
        store.writableDatabase.execSQL(
            """CREATE TRIGGER fail_second BEFORE INSERT ON station_override WHEN NEW.station_id='hz:101'
               BEGIN SELECT RAISE(ABORT,'simulated write failure'); END"""
        )
        assertThrows(SQLiteException::class.java) { store.apply(manifest, "delta.json", delta) }
        val rolledBack = store.load()
        assertEquals(emptyList<StationChange>(), rolledBack.changes)
        assertEquals(StationOverlayVersion(), rolledBack.state)
        store.writableDatabase.execSQL("DROP TRIGGER fail_second")
        assertTrue(store.apply(manifest, "delta.json", delta))
    }

    @Test fun concurrentDuplicateDeliveryCommitsOnce() {
        StationOverlayStore(context, ids, name).use { other ->
            val start = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val attempts = listOf(store, other).map { helper ->
                    pool.submit(Callable {
                        start.await()
                        helper.apply(manifest, "delta.json", delta)
                    })
                }
                start.countDown()
                assertEquals(1, attempts.count { it.get(15, TimeUnit.SECONDS) })
                assertEquals(store.load(), other.load())
            } finally {
                start.countDown()
                pool.shutdownNow()
            }
        }
    }
}
