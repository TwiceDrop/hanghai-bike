package cn.hanghai.bike

import android.content.Context
import java.io.File

/** SQLite and memory-mapped graphs need a filesystem path. Publish each copy atomically. */
@Synchronized
internal fun cachedAsset(context: Context, name: String): File {
    val crc =
        java.util.zip.ZipFile(context.applicationInfo.sourceDir).use { apk ->
            checkNotNull(apk.getEntry("assets/$name")).crc
        }
    val file = File(context.noBackupFilesDir, "$name-$crc")
    if (!file.exists()) {
        val tmp = File.createTempFile("offline-", ".tmp", file.parentFile)
        try {
            context.assets.open(name).use { src ->
                tmp.outputStream().use { dst -> src.copyTo(dst, 256 * 1024) }
            }
            check(tmp.renameTo(file)) { "无法保存离线数据" }
            context.noBackupFilesDir
                .listFiles()
                ?.filter { it.name.startsWith("$name-") && it != file }
                ?.forEach(File::delete)
        } finally {
            tmp.delete()
        }
    }
    return file
}
