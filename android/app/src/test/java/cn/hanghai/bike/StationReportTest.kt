package cn.hanghai.bike

import org.junit.Assert.*
import org.junit.Test

class StationReportTest {
    private val revision = StationRevision("a".repeat(64), 3)
    private val site = Station("hz:101", "东门", "杭州", GeoPoint(120.33032205, 30.30221806), "0001", true, "", "东街", false)

    @Test fun mapCoordinatesBecomeWgs84IntegersInLongitudeLatitudeOrder() {
        assertEquals(ReportPoint(1203303221, 303022181), ReportPoint.from(site.point))
        val edge = GeoPoint(121.15, 28.98)
        assertEquals(edge, ReportPoint.from(edge)!!.geo())
        assertNull(ReportPoint.from(GeoPoint(30.3, 120.3)))
        assertNull(ReportPoint.from(GeoPoint(Double.NaN, 30.0)))
    }

    @Test fun onlyActiveHangzhouStationsCanOpenTheExistingStationReport() {
        assertTrue(site.acceptsReport())
        for (other in listOf(site.copy(city = "海宁", id = "hn:1"), site.copy(inactive = true))) {
            assertFalse(other.acceptsReport())
            assertThrows(IllegalArgumentException::class.java) { StationReport.existing(other, revision) }
        }
    }

    @Test fun fourReportTypesHaveDistinctCompletionRequirements() {
        val pin = ReportPoint.from(GeoPoint(120.36, 30.31))!!
        val add = StationReport.missing(pin, revision)
        assertNotNull(add.validationMessage())
        assertNull(add.copy(proposed = add.proposed.copy(name = "桥东")).validationMessage())
        val correct = StationReport.existing(site, revision)
        assertNotNull(correct.validationMessage())
        assertNull(correct.copy(proposed = correct.proposed.copy(number = "0002")).validationMessage())
        val move = correct.changeType(StationReportType.Move)
        assertNotNull(move.validationMessage())
        val relocated = move.copy(proposed = move.proposed.copy(point = pin))
        assertNull(relocated.validationMessage())
        assertEquals(correct.original, relocated.original)
        assertEquals(relocated, relocated.changeType(StationReportType.Move))
        assertEquals(correct.proposed.point, relocated.changeType(StationReportType.Correct).proposed.point)
        val retire = correct.changeType(StationReportType.Retire)
        assertNotNull(retire.validationMessage())
        assertNull(retire.copy(note = "现场已拆除").validationMessage())
    }
}
