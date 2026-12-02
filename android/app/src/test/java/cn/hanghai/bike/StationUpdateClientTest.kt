package cn.hanghai.bike

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class StationUpdateClientTest {
    private val base = "a".repeat(64)
    private fun delta(from: Long) = StationPackageRef("delta/$from.json", 16, base, from, from + 1)
    private val full = StationPackageRef("full.json", 32, base, null, 3)
    private val manifest = StationManifest(base, 3, Instant.EPOCH, (0L..2).map(::delta), full)

    @Test fun downloadsOnlyMissingDeltasAndNeverReappliesTheLatestSnapshot() {
        assertEquals(manifest.deltas, manifest.packagesAfter(StationRevision(base, 0)))
        assertEquals(listOf(delta(2)), manifest.packagesAfter(StationRevision(base, 2)))
        assertTrue(manifest.packagesAfter(StationRevision(base, 3)).isEmpty())
    }

    @Test fun aGapAnywhereUsesTheCumulativeSnapshotOrFailsBeforeWriting() {
        for (missing in manifest.deltas) {
            val broken = manifest.copy(deltas = manifest.deltas - missing)
            assertEquals(listOf(full), broken.packagesAfter(StationRevision(base, 0)))
            assertThrows(IllegalArgumentException::class.java) {
                broken.copy(snapshot = null).packagesAfter(StationRevision(base, 0))
            }
        }
    }

    @Test fun rejectsAnotherApkBaseAndVersionRegression() {
        for (local in listOf(StationRevision("b".repeat(64), 0), StationRevision(base, 4))) {
            assertThrows(IllegalArgumentException::class.java) { manifest.packagesAfter(local) }
        }
    }

    @Test fun downloadLimitAlsoAppliesToChunkedBodies() {
        val payload = ByteArray(8193) { it.toByte() }
        assertArrayEquals(payload, readStationBytes(payload.inputStream(), payload.size))
        assertThrows(IllegalArgumentException::class.java) { readStationBytes(payload.inputStream(), payload.size - 1) }
    }
}
