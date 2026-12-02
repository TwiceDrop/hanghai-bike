package cn.hanghai.bike

import org.junit.Assert.*
import org.junit.Test

class StationSnapshotTest {
    private val west = Station("hz:1413", "南大街南", "杭州", GeoPoint(120.30, 30.40), "7437", true, "", "", false)
    private val east = west.copy(id = "hn:500000317", city = "海宁")
    private val other = west.copy(id = "hz:101", name = "同城站")
    private val base = Catalog(listOf(west, east, other), west.id to east.id, other.id to east.id)
    private val moved = PublishedStation(
        "hz", "新位置", 1203303220, 303022180, "", listOf("别称"), "field_review", false, "00101", null, null,
    )

    private fun snapshot(vararg changes: StationChange) =
        StationSnapshot(base, StoredStationOverlay("base", StationOverlayVersion(1), changes.toList()))

    @Test fun transferIsReboundByIdAndRetirementDisablesBothDirections() {
        val relocated = snapshot(StationChange(west.id, moved))
        val rebound = relocated.catalog.transfer
        assertSame(relocated.catalog.byId[west.id], rebound.first)
        assertEquals(GeoPoint(120.330322, 30.302218), rebound.first.point)
        assertEquals(rebound, relocated.catalog.transferFrom("杭州"))
        assertEquals(rebound.second to rebound.first, relocated.catalog.transferFrom("海宁"))
        for (retired in listOf(west, east)) {
            val updated = snapshot(StationChange(retired.id, null))
            assertTrue(updated.catalog.byId.getValue(retired.id).inactive)
            assertNull(updated.catalog.transferFrom("杭州"))
            assertNull(updated.catalog.transferFrom("海宁"))
            assertTrue(other in updated.overview.active)
        }
        assertEquals(west, base.transfer.first)
        assertEquals(rebound, relocated.catalog.transferFrom("杭州"))
    }

    @Test fun selectionFollowsMovesButRetirementKeepsTheLastChosenCoordinate() {
        val relocated = snapshot(StationChange(other.id, moved))
        val retired = snapshot(StationChange(other.id, null))
        val selection = relocated.resolve(other.asPlace())
        assertEquals("新位置", selection.name)
        assertEquals(GeoPoint(120.330322, 30.302218), selection.point)
        assertEquals(other.id, selection.stationId)

        val detached = retired.resolve(selection)
        assertEquals(selection.copy(stationId = null), detached)
        assertSame(detached, relocated.resolve(detached))
        assertEquals(detached, relocated.resolve(selection, "other-apk"))
        assertEquals(east.asPlace(), relocated.resolve(east.asPlace(), "other-apk"))
        val unknown = selection.copy(stationId = "hz:unknown")
        assertEquals(detached, relocated.resolve(unknown))
    }

    @Test fun planningRevisionIncludesBothCatalogIdentityAndOverlayVersion() {
        val revision = snapshot().revision
        assertEquals(StationRevision("base", 1), revision)
        assertNotEquals(StationRevision("another-base", 1), revision)
        assertNotEquals(StationRevision("base", 2), revision)
    }

    @Test fun cumulativeOverlayIsAppliedToBaseAndRebindsExample() {
        val id = "hz:ugc:00000000-0000-4000-8000-000000000001"
        val current = snapshot(StationChange(other.id, moved), StationChange(id, moved.copy(name = "新站")))
        assertSame(current.catalog.byId[other.id], current.catalog.example.first)
        assertEquals("00101", current.catalog.example.first.number)
        assertEquals(setOf(other.id), current.hiddenBaseIds)
        assertEquals(setOf(other.id, id), current.published.keys)
        assertEquals(3, current.overview.hangzhou)
        val next = snapshot(StationChange(id, null))
        assertNull(next.catalog.byId[id])
        assertEquals(other, next.catalog.example.first)
        assertTrue(current.overview.active.any { it.id == id })
        assertSame(base, snapshot().catalog)
    }
}
