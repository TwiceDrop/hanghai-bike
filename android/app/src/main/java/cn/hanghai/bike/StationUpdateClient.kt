package cn.hanghai.bike

import android.content.SharedPreferences
import android.database.sqlite.SQLiteException
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val stationCheckInterval = TimeUnit.DAYS.toMillis(1)
private val retryInterval = TimeUnit.HOURS.toMillis(1)
private const val MANIFEST_LIMIT = 256 * 1024
private const val PACKAGE_LIMIT = 8 * 1024 * 1024

internal fun StationManifest.packagesAfter(local: StationRevision): List<StationPackageRef> {
    require(baseId == local.baseId && latestVersion >= local.version)
    val pending = deltas.filter { it.toVersion > local.version }
    var version = local.version
    for (delta in pending) {
        if (delta.fromVersion != version) break
        version = delta.toVersion
    }
    if (version == latestVersion) return pending
    return listOf(requireNotNull(snapshot) { "Incomplete station delta chain" })
}

internal enum class StationCheckResult(val label: String) {
    Current("已是最新版本"), Updated("站点数据已更新"),
    Unavailable("暂时无法获取更新，请稍后重试"), Invalid("更新包校验失败"),
    Storage("本机站点数据读写失败"),
}

internal data class StationCheckStatus(
    val checking: Boolean = false,
    val lastSuccess: Long = 0,
    val result: StationCheckResult? = null,
)

private class SourcesUnavailable(cause: IOException) : IOException(cause)

/** Foreground, periodic and manual callers share the same in-process check and disk checkpoint. */
internal class StationUpdateClient(
    private val data: StationDataAccess,
    private val preferences: SharedPreferences,
    private val sources: List<URI>,
    private val fetch: (URI, Int) -> ByteArray = ::downloadStationFile,
    private val now: () -> Long = System::currentTimeMillis,
) {
    init {
        require(sources.isNotEmpty() && sources.all {
            it.scheme == "https" && it.host != null && it.userInfo == null &&
                it.query == null && it.fragment == null && it.path.endsWith('/')
        })
    }

    private val lock = Mutex()
    private val completed = AtomicLong()
    private val current = MutableStateFlow(StationCheckStatus())
    val status = current.asStateFlow()

    suspend fun check(force: Boolean = false): StationCheckStatus {
        val observed = completed.get()
        return lock.withLock {
            // A completed check satisfies everyone who arrived while it was running.
            // A skipped or cancelled check leaves the next caller free to run.
            if (observed != completed.get()) return@withLock current.value
            try {
                runInterruptible(Dispatchers.IO) { checkBlocking(force) }
            } finally {
                current.value = current.value.copy(checking = false)
            }
            current.value
        }
    }

    private fun checkBlocking(force: Boolean) {
        val local = try {
            data.revision()
        } catch (e: IOException) {
            current.value = current.value.copy(result = StationCheckResult.Storage)
            return
        } catch (e: SQLiteException) {
            current.value = current.value.copy(result = StationCheckResult.Storage)
            return
        }
        val key = local.baseId
        val success = preferences.getLong("success_$key", 0)
        val attempt = preferences.getLong("attempt_$key", 0)
        val previous = preferences.getString("result_$key", null)
        val saved = StationCheckStatus(lastSuccess = success, result = StationCheckResult.entries.find { it.name == previous })
        val interval = if (saved.result == StationCheckResult.Current || saved.result == StationCheckResult.Updated) stationCheckInterval else retryInterval
        if (!force && attempt > 0 && now() - attempt in 0 until interval) {
            current.value = saved
            return
        }
        current.value = saved.copy(checking = true)
        val result = try {
            update(local)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InterruptedException) {
            throw e
        } catch (e: SourcesUnavailable) {
            StationCheckResult.Unavailable
        } catch (e: SQLiteException) {
            Log.w("StationUpdate", "Could not commit station update", e)
            StationCheckResult.Storage
        } catch (e: Exception) {
            Log.w("StationUpdate", "Rejected station update", e)
            StationCheckResult.Invalid
        }
        checkInterrupted()
        val finished = now()
        val caughtUp = result == StationCheckResult.Current || result == StationCheckResult.Updated
        val editor = preferences.edit().putLong("attempt_$key", finished).putString("result_$key", result.name)
        if (caughtUp) editor.putLong("success_$key", finished)
        editor.apply()
        current.value = StationCheckStatus(lastSuccess = if (caughtUp) finished else success, result = result)
        completed.incrementAndGet()
    }

    private fun update(local: StationRevision): StationCheckResult {
        val roots = sources.map { it.resolve("${local.baseId}/") }
        val (source, bytes) = readFrom(roots, "manifest.json", MANIFEST_LIMIT)
        val manifest = StationUpdates.manifest(bytes)
        val packages = manifest.packagesAfter(local)
        val mirrors = listOf(source) + roots.filterNot { it == source }
        for (ref in packages) {
            require(ref.bytes <= PACKAGE_LIMIT)
            val (_, payload) = readFrom(mirrors, ref.path, ref.bytes.toInt())
            checkInterrupted()
            // Store verifies descriptor size, digest, schema, base and transaction predecessor.
            data.apply(manifest, ref, payload)
        }
        return if (packages.isEmpty()) StationCheckResult.Current else StationCheckResult.Updated
    }

    private fun readFrom(roots: List<URI>, path: String, limit: Int): Pair<URI, ByteArray> {
        var last: IOException? = null
        for (root in roots) {
            checkInterrupted()
            val url = root.resolve(path)
            require(url.rawAuthority == root.rawAuthority && url.scheme == root.scheme && url.rawPath.startsWith(root.rawPath))
            try {
                return root to fetch(url, limit)
            } catch (e: IOException) {
                last = e
            }
        }
        checkInterrupted()
        throw SourcesUnavailable(checkNotNull(last))
    }
}

private fun checkInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedException()
}

private fun downloadStationFile(url: URI, limit: Int): ByteArray {
    val connection = url.toURL().openConnection() as HttpsURLConnection
    try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 6000
        connection.readTimeout = 8000
        if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
        require(connection.contentLengthLong <= limit)
        return connection.inputStream.use { readStationBytes(it, limit) }
    } finally {
        connection.disconnect()
    }
}

internal fun readStationBytes(input: InputStream, limit: Int): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        checkInterrupted()
        val count = input.read(buffer)
        if (count < 0) return result.toByteArray()
        require(count <= limit - result.size()) { "Station download exceeds size limit" }
        result.write(buffer, 0, count)
    }
}
