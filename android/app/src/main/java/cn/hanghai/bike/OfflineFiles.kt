package cn.hanghai.bike

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

private val assetLocks = ConcurrentHashMap<String, Any>()
private val published = ConcurrentHashMap<String, File>()

/** Keep CRC-named files across upgrades, validating metadata once per installed APK. */
internal fun cachedAsset(context: Context, name: String): File {
    published[name]
        ?.takeIf { it.isFile }
        ?.let {
            return it
        }
    return synchronized(assetLocks.getOrPut(name) { Any() }) {
        published[name]
            ?.takeIf { it.isFile }
            ?.let {
                return@synchronized it
            }
        val apk = context.applicationInfo.sourceDir
        val install = context.packageManager.getPackageInfo(context.packageName, 0)
        val stamp = "$apk/${install.lastUpdateTime}"
        val prefs = context.getSharedPreferences("offline_asset_versions", Context.MODE_PRIVATE)
        val crc = prefs.getLong("$name-crc", -1)
        val length = prefs.getLong("$name-length", -1)
        val meta =
            if (prefs.getString("$name-install", null) == stamp && crc >= 0 && length >= 0) {
                crc to length
            } else
                ZipFile(apk).use { zip ->
                    val entry = zip.getEntry("assets/$name") ?: throw IOException("缺少离线数据 $name")
                    entry.crc to entry.size
                }
        val dir = context.noBackupFilesDir
        val file = File(dir, "$name-${meta.first}")
        if (!file.isFile || file.length() != meta.second) {
            val tmp = File.createTempFile("offline-", ".tmp", dir)
            try {
                context.assets.open(name).use { src ->
                    tmp.outputStream().use { dst ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException()
                            val n = src.read(buffer)
                            if (n < 0) break
                            dst.write(buffer, 0, n)
                        }
                    }
                }
                if (tmp.length() != meta.second || !tmp.renameTo(file))
                    throw IOException("无法保存离线数据 $name")
                dir.listFiles()
                    ?.filter { it.name.startsWith("$name-") && it != file }
                    ?.forEach(File::delete)
            } finally {
                tmp.delete()
            }
        }
        prefs
            .edit()
            .putString("$name-install", stamp)
            .putLong("$name-crc", meta.first)
            .putLong("$name-length", meta.second)
            .apply()
        published[name] = file
        file
    }
}
