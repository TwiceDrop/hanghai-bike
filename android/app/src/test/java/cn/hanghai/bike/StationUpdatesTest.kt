package cn.hanghai.bike

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class StationUpdatesTest {
    private val bytes = "abc".encodeToByteArray()
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val first = StationPackageRef("updates/1.json", 3, hash, 0, 1)
    private val current = StationOverlayVersion(1, hash)

    @Test fun checksumUsesExactBytes() {
        assertEquals(hash, stationBaseId(bytes.inputStream()))
        first.verify(bytes)
        assertThrows(IllegalArgumentException::class.java) { first.verify("abd".encodeToByteArray()) }
        assertThrows(IllegalArgumentException::class.java) { first.verify("abc\n".encodeToByteArray()) }
    }

    @Test fun incrementalVersionsAndIdempotence() {
        assertTrue(StationOverlayVersion().needsApply(first))
        assertFalse(current.needsApply(first))
        assertTrue(current.needsApply(first.copy(fromVersion = 1, toVersion = 2)))
        assertThrows(IllegalArgumentException::class.java) { current.needsApply(first.copy(sha256 = "0".repeat(64))) }
        assertThrows(IllegalArgumentException::class.java) { current.needsApply(first.copy(fromVersion = 2, toVersion = 3)) }
        assertThrows(IllegalArgumentException::class.java) { first.copy(toVersion = 3) }
        assertThrows(IllegalArgumentException::class.java) { first.copy(fromVersion = -1, toVersion = 0) }
    }

    @Test fun snapshotsCanBridgeAGapButCannotRollBack() {
        assertTrue(current.needsApply(first.copy(fromVersion = null, toVersion = 3)))
        assertThrows(IllegalArgumentException::class.java) { current.needsApply(first.copy(fromVersion = null, toVersion = 0)) }
        assertThrows(IllegalArgumentException::class.java) { StationOverlayVersion(3, hash).needsApply(first) }
    }

    @Test fun descriptorsStayRelativeOrderedAndUnambiguous() {
        for (bad in listOf("../1", "%2e%2e/1", "/delta", "https://example.org/delta", "d?q=1", "dir\\file")) {
            assertThrows(Exception::class.java) { first.copy(path = bad) }
        }
        val second = first.copy(path = "updates/2.json", fromVersion = 1, toVersion = 2)
        val manifest = StationManifest(hash, 2, Instant.EPOCH, listOf(first, second), null)
        assertEquals(first, manifest.file(first.path))
        assertThrows(IllegalArgumentException::class.java) { manifest.file("missing") }
        assertThrows(IllegalArgumentException::class.java) { manifest.copy(deltas = listOf(second, first)) }
        assertThrows(IllegalArgumentException::class.java) { manifest.copy(deltas = listOf(first, second.copy(path = first.path))) }
        assertThrows(IllegalArgumentException::class.java) { manifest.copy(snapshot = second.copy(fromVersion = null, toVersion = 1)) }
    }

    @Test fun rowIdentitiesBelongToHangzhouAndTheInstalledBase() {
        val known = setOf("hz:101", "hn:500000317")
        StationChange("hz:101", null).validateId(known)
        StationChange("hz:ugc:00000000-0000-4000-8000-000000000001", null).validateId(known)
        for (id in listOf("hz:102", "hn:500000317", "hz:ugc:1", "990001"))
            assertThrows(IllegalArgumentException::class.java) { StationChange(id, null).validateId(known) }
    }

    @Test fun canonicalCoordinatesPreserveE7AndRejectTransposition() {
        val station = PublishedStation("hz", "站点", 1_180_000_000, 289_800_000, "", emptyList(), "operator", false, "0001", 0, null)
        assertEquals("0001", station.number)
        station.copy(lonE7 = 1_211_500_000, latE7 = 310_000_000)
        assertThrows(IllegalArgumentException::class.java) { station.copy(lonE7 = station.latE7, latE7 = station.lonE7) }
        assertThrows(IllegalArgumentException::class.java) { station.copy(latE7 = 310_000_001) }
        assertThrows(IllegalArgumentException::class.java) { station.copy(dockCount = -1) }
    }
}
