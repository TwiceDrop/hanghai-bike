package cn.hanghai.bike

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.time.LocalDate
import org.json.JSONArray

internal data class StoredStationOverlay(
    val baseId: String,
    val state: StationOverlayVersion,
    val changes: List<StationChange>,
)

/** Blocking I/O. Open and use on an I/O dispatcher. The APK owns the base, the manifest cannot select it. */
internal class StationOverlayStore(
    context: Context,
    private val baseStationIds: () -> Set<String>,
    databaseName: String = "station_overlay.sqlite",
) : SQLiteOpenHelper(context, databaseName, null, 1) {
    constructor(context: Context, baseStationIds: Set<String>, databaseName: String = "station_overlay.sqlite") :
        this(context, { baseStationIds }, databaseName)

    fun revision() = StationRevision(baseId, readVersion(readableDatabase).version)

    val baseId = context.assets.open("stations.idx").use(::stationBaseId)

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS overlay_meta(
                base_id TEXT PRIMARY KEY NOT NULL, applied_version INTEGER NOT NULL,
                last_package_sha256 TEXT)"""
        )
        db.execSQL(
            """CREATE TABLE IF NOT EXISTS station_override(
                base_id TEXT NOT NULL, station_id TEXT NOT NULL,
                op TEXT NOT NULL CHECK(op IN ('upsert','retire')), changed_version INTEGER NOT NULL,
                operator TEXT, name TEXT, lon_e7 INTEGER, lat_e7 INTEGER, address TEXT,
                aliases_json TEXT, source TEXT, checked INTEGER, number TEXT, dock_count INTEGER, source_date TEXT,
                PRIMARY KEY(base_id, station_id))"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Unsupported station overlay migration: $oldVersion to $newVersion")
    }

    /** true only when a new state is committed. A byte-identical retry returns false. */
    fun apply(manifest: StationManifest, path: String, payload: ByteArray): Boolean {
        require(manifest.baseId == baseId) { "Station manifest belongs to a different APK base" }
        val ref = manifest.file(path)
        val changes = StationUpdates.changes(payload, ref, baseId, baseStationIds())
        val db = writableDatabase
        db.beginTransaction()
        try {
            // Check under the write lock: another import may have advanced the version while parsing.
            if (!readVersion(db).needsApply(ref)) return false
            if (ref.fromVersion == null) db.delete("station_override", "base_id=?", arrayOf(baseId))
            for (change in changes) {
                val values = ContentValues().apply {
                    put("base_id", baseId)
                    put("station_id", change.id)
                    put("changed_version", ref.toVersion)
                    put("op", if (change.station == null) "retire" else "upsert")
                    change.station?.let { s ->
                        put("operator", s.operator)
                        put("name", s.name)
                        put("lon_e7", s.lonE7)
                        put("lat_e7", s.latE7)
                        put("address", s.address)
                        put("aliases_json", JSONArray(s.aliases).toString())
                        put("source", s.source)
                        put("checked", s.checked)
                        put("number", s.number)
                        put("dock_count", s.dockCount)
                        put("source_date", s.sourceDate?.toString())
                    }
                }
                db.replaceOrThrow("station_override", null, values)
            }
            val meta = ContentValues().apply {
                put("base_id", baseId)
                put("applied_version", ref.toVersion)
                put("last_package_sha256", ref.sha256)
            }
            db.replaceOrThrow("overlay_meta", null, meta)
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    /** Read rows and their version atomically, even when a second helper imports a package. */
    fun load(): StoredStationOverlay {
        val db = readableDatabase
        db.beginTransactionNonExclusive()
        try {
            val state = readVersion(db)
            val changes = db.rawQuery(
                """SELECT station_id,op,operator,name,lon_e7,lat_e7,address,aliases_json,source,
                   checked,number,dock_count,source_date FROM station_override
                   WHERE base_id=? ORDER BY station_id""",
                arrayOf(baseId),
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val station = if (c.getString(1) == "retire") null else {
                            val aliases = JSONArray(c.getString(7))
                            PublishedStation(
                                c.getString(2), c.getString(3), c.getInt(4), c.getInt(5),
                                c.getString(6), List(aliases.length()) { aliases.getString(it) },
                                c.getString(8), c.getInt(9) != 0, c.getString(10),
                                if (c.isNull(11)) null else c.getInt(11),
                                c.getString(12)?.let(LocalDate::parse),
                            )
                        }
                        add(StationChange(c.getString(0), station))
                    }
                }
            }
            db.setTransactionSuccessful()
            return StoredStationOverlay(baseId, state, changes)
        } finally {
            db.endTransaction()
        }
    }

    private fun readVersion(db: SQLiteDatabase): StationOverlayVersion =
        db.rawQuery(
            "SELECT applied_version,last_package_sha256 FROM overlay_meta WHERE base_id=?",
            arrayOf(baseId),
        ).use { c ->
            if (c.moveToFirst()) StationOverlayVersion(c.getLong(0), c.getString(1)) else StationOverlayVersion()
        }
}
