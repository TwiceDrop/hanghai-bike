package cn.hanghai.bike

import android.util.JsonReader
import android.util.JsonToken
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

private val digestPattern = Regex("[0-9a-f]{64}")
internal val legacyHangzhouId = Regex("hz:[1-9][0-9]*")
private val communityId = Regex("hz:ugc:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

internal fun stationBaseId(input: InputStream): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        hash.update(buffer, 0, count)
    }
    return hash.digest().joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

internal data class StationPackageRef(
    val path: String,
    val bytes: Long,
    val sha256: String,
    val fromVersion: Long?, // null denotes a full snapshot of the overlay
    val toVersion: Long,
) {
    init {
        val uri = URI(path)
        require(!uri.isAbsolute && uri.rawAuthority == null && uri.rawQuery == null && uri.rawFragment == null)
        require(!uri.path.contains('\\') && uri.path.split('/').none { it.isEmpty() || it == "." || it == ".." })
        require(bytes > 0 && digestPattern.matches(sha256))
        require(toVersion >= 0)
        if (fromVersion != null) require(fromVersion >= 0 && toVersion - fromVersion == 1L)
    }

    fun verify(payload: ByteArray) {
        require(bytes == payload.size.toLong()) { "Station package size mismatch" }
        require(sha256 == stationBaseId(payload.inputStream())) { "Station package digest mismatch" }
    }
}

internal data class StationManifest(
    val baseId: String,
    val latestVersion: Long,
    val publishedAt: Instant,
    val deltas: List<StationPackageRef>,
    val snapshot: StationPackageRef?,
) {
    init {
        require(digestPattern.matches(baseId) && latestVersion >= 0)
        require(deltas.all { it.fromVersion != null && it.toVersion <= latestVersion })
        require(deltas.zipWithNext().all { (a, b) -> a.toVersion < b.toVersion })
        require(snapshot == null || snapshot.fromVersion == null && snapshot.toVersion == latestVersion)
        val files = deltas + listOfNotNull(snapshot)
        require(files.distinctBy { it.path }.size == files.size)
    }

    fun file(path: String): StationPackageRef =
        deltas.find { it.path == path }
            ?: snapshot?.takeIf { it.path == path }
            ?: throw IllegalArgumentException("Station package is not in manifest")
}

internal val stationLonE7 = 1_180_000_000..1_211_500_000
internal val stationLatE7 = 289_800_000..310_000_000

internal data class PublishedStation(
    val operator: String,
    val name: String,
    val lonE7: Int,
    val latE7: Int,
    val address: String,
    val aliases: List<String>,
    val source: String,
    val checked: Boolean,
    val number: String?,
    val dockCount: Int?,
    val sourceDate: LocalDate?,
) {
    init {
        require(operator == "hz" && name.isNotBlank())
        require(lonE7 in stationLonE7 && latE7 in stationLatE7)
        require(source in setOf("open_data", "operator", "field_review"))
        require(dockCount == null || dockCount >= 0)
    }
}

/** null station is a retire tombstone, including when reading a cumulative snapshot. */
internal data class StationChange(val id: String, val station: PublishedStation?) {
    fun validateId(baseStationIds: Set<String>) {
        require(communityId.matches(id) || legacyHangzhouId.matches(id) && id in baseStationIds) {
            "Unknown or invalid Hangzhou station ID: $id"
        }
    }
}

internal data class StationOverlayVersion(val version: Long = 0, val lastDigest: String? = null) {
    fun needsApply(ref: StationPackageRef): Boolean {
        if (ref.toVersion == version && lastDigest != null) {
            require(ref.sha256 == lastDigest) { "Conflicting station package for version $version" }
            return false
        }
        require(ref.toVersion >= version && (ref.fromVersion == null || ref.fromVersion == version)) {
            "Station package cannot follow version $version"
        }
        return true
    }
}

internal object StationUpdates {
    fun manifest(payload: ByteArray): StationManifest {
        val json = document(payload)
        require(json.integer("schema_version") == 1L)
        val publishedAt = json.string("published_at")
        require(publishedAt.endsWith('Z'))
        fun descriptor(entry: JSONObject, from: Long?) = StationPackageRef(
            entry.string("path"), entry.integer("bytes"), entry.string("sha256"), from, entry.integer("to_version")
        )
        return StationManifest(
            json.string("base_id"), json.integer("latest_version"), Instant.parse(publishedAt),
            json.getJSONArray("deltas").objects().map { descriptor(it, it.integer("from_version")) },
            json.nullable("snapshot") { descriptor(json.getJSONObject(it), null) },
        )
    }

    fun changes(
        payload: ByteArray,
        ref: StationPackageRef,
        baseId: String,
        baseStationIds: Set<String>,
    ): List<StationChange> {
        ref.verify(payload)
        val json = document(payload)
        require(json.integer("schema_version") == 1L && json.string("base_id") == baseId)
        require(json.integer("to_version") == ref.toVersion)
        require(json.nullable("from_version", json::integer) == ref.fromVersion)
        require(json.string("kind") == if (ref.fromVersion == null) "snapshot" else "delta")
        val seen = HashSet<String>()
        val changes = json.getJSONArray("changes").objects().map { entry ->
            val id = entry.string("station_id")
            require(seen.add(id)) { "Duplicate station ID: $id" }
            val station = when (entry.string("op")) {
                "upsert" -> readStation(entry.getJSONObject("station"))
                "retire" -> {
                    require(!entry.has("station"))
                    null
                }
                else -> throw IllegalArgumentException("Unknown station operation")
            }
            StationChange(id, station).also { it.validateId(baseStationIds) }
        }
        require(ref.toVersion != 0L || changes.isEmpty())
        return changes
    }

    private fun readStation(json: JSONObject): PublishedStation = PublishedStation(
        json.string("operator"), json.string("name"), json.int("lon_e7"), json.int("lat_e7"),
        json.string("address"), json.getJSONArray("aliases").strings(), json.string("source"),
        json.get("checked") as? Boolean ?: throw IllegalArgumentException("Expected boolean: checked"),
        json.nullable("number", json::string), json.nullable("dock_count", json::int),
        json.nullable("source_date") {
            val date = json.string(it)
            require(date.length == 10)
            LocalDate.parse(date)
        },
    )

    // JSONObject(String) accepts comments, duplicate keys and octal integers on Android.
    // Use Android's strict tokenizer, keeping org.json as the object representation.
    private fun document(payload: ByteArray): JSONObject =
        JsonReader(payload.decodeToString(throwOnInvalidSequence = true).reader()).use { reader ->
            val root = readValue(reader, 0) as? JSONObject ?: throw IllegalArgumentException("Expected JSON object")
            require(reader.peek() == JsonToken.END_DOCUMENT)
            root
        }

    private fun readValue(reader: JsonReader, depth: Int): Any {
        require(depth <= 32) { "Station JSON is too deeply nested" }
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val field = reader.nextName()
                    require(!has(field)) { "Duplicate JSON field: $field" }
                    put(field, readValue(reader, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray()
                while (reader.hasNext()) put(readValue(reader, depth + 1))
                reader.endArray()
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().toLong()
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> {
                reader.nextNull()
                JSONObject.NULL
            }
            else -> throw IllegalArgumentException("Unexpected JSON token")
        }
    }
}

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
private fun JSONArray.strings() = List(length()) { requireNotNull(get(it) as? String) { "Expected string in aliases" } }
private fun JSONObject.string(key: String) = requireNotNull(get(key) as? String) { "Expected string: $key" }
private fun JSONObject.integer(key: String) = requireNotNull(get(key) as? Long) { "Expected integer: $key" }
private fun JSONObject.int(key: String) = Math.toIntExact(integer(key))
private fun <T> JSONObject.nullable(key: String, read: (String) -> T): T? =
    if (get(key) === JSONObject.NULL) null else read(key)
