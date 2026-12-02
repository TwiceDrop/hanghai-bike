package cn.hanghai.bike

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class StationReportIntegrationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val namespace = "report-test-${UUID.randomUUID()}"
    private val local = object : ContextWrapper(context) {
        override fun getSharedPreferences(name: String, mode: Int) =
            super.getSharedPreferences("${namespace}_$name", mode)
    }
    private val prefs = local.getSharedPreferences("station_report_drafts", Context.MODE_PRIVATE)
    private val drafts = StationReportDrafts(local)
    private val revision = StationRevision("a".repeat(64), 5)
    private val station = Station("hz:101", "智格东门", "杭州", GeoPoint(120.33, 30.30), "0101", true, "", "东街", false)
    private val proposed = ReportPoint(1203303220, 303022180)

    @After fun clean() { prefs.edit().clear().commit() }

    private fun extract(body: String): JSONObject {
        val fenced = body.substringAfter("\n```json\n").removeSuffix("\n```")
        assertTrue(body.endsWith("\n```"))
        assertEquals(1, body.lineSequence().count { it == "```json" })
        assertEquals(1, body.lineSequence().count { it == "```" })
        return JSONObject(fenced)
    }

    @Test fun issueRoundTripsChineseAndAllFourTypesInOneMachineReadableBlock() {
        val correction = StationReport.existing(station, revision)
        val blank = StationReport.missing(proposed, revision)
        val move = correction.changeType(StationReportType.Move).copy(proposed = correction.proposed.copy(point = proposed))
        val retire = correction.changeType(StationReportType.Retire).copy(note = "现场已拆")
        val add = blank.copy(proposed = blank.proposed.copy(name = "东门 & #一号"), note = "原样保留：\n```\n\"？\" + %")
        for (report in listOf(add, correction.copy(note = "站名有误"), move, retire)) {
            val body = report.issueBody()
            val uri = report.prefillUrl()!!
            assertEquals("github.com", uri.host)
            assertEquals("/TwiceDrop/hanghai-bike-data/issues/new", uri.path)
            assertEquals(body, uri.getQueryParameter("body"))
            val json = extract(body)
            assertEquals(report.reportId, json.getString("report_id"))
            assertEquals(report.type.code, json.getString("type"))
            assertEquals(revision.baseId, json.getString("base_id"))
            assertEquals(5L, json.getLong("base_version"))
            assertEquals("WGS84", json.getString("crs"))
            assertEquals(report.note, json.getString("note"))
            if (report.type == StationReportType.Add) {
                assertTrue(json.isNull("station_id") && json.isNull("original"))
            } else {
                assertEquals("hz:101", json.getString("station_id"))
                assertEquals(1203300000, json.getJSONObject("original").getInt("lon_e7"))
                assertEquals("0101", json.getJSONObject("original").getString("number"))
            }
            if (report == retire) assertTrue(json.isNull("proposed"))
            if (report == move || report == add) {
                val point = json.getJSONObject("proposed")
                assertTrue(point.get("lon_e7") is Int && point.get("lat_e7") is Int)
                assertEquals(proposed.lonE7, point.getInt("lon_e7"))
                assertEquals(proposed.latE7, point.getInt("lat_e7"))
            }
        }
        val long = add.copy(note = "现场记录&+ ".repeat(300))
        assertNull(long.prefillUrl())
        assertEquals(long.note, extract(long.issueBody()).getString("note"))
    }

    @Test fun offlineAndOversizedHandoffsKeepTheCompleteBodyAvailable() {
        val report = StationReport.existing(station, revision).copy(note = "请复核 & 新站号".repeat(150))
        drafts.save(report)
        val prefill = report.prefillUrl()
        assertNull(prefill)
        val events = mutableListOf<String>()
        val copy = { events.add(report.issueBody()) }
        val launch = { uri: android.net.Uri -> events.add(uri.toString()); Unit }
        assertEquals(ReportHandoff.Offline, openReportPage(prefill, false, copy, launch))
        assertTrue(events.isEmpty())
        assertEquals(ReportHandoff.CopyFailed, openReportPage(prefill, true, { false }, launch))
        assertTrue(events.isEmpty())
        assertEquals(ReportHandoff.Opened, openReportPage(prefill, true, copy, launch))
        assertEquals(listOf(report.issueBody(), StationReport.issuePage.toString()), events)
        val short = report.copy(note = "站号有误").prefillUrl()!!
        assertEquals(ReportHandoff.NoBrowser, openReportPage(short, true, { error("unexpected clipboard write") }) {
            throw android.content.ActivityNotFoundException()
        })
        assertEquals(ReportHandoff.Opened, openReportPage(short, true, { error("unexpected clipboard write") }, launch))
        assertEquals(short.toString(), events.last())
        assertEquals(listOf(report), drafts.all())
    }

    @Test fun draftsReopenAfterMovePickingAndNeverPublishToTheStationRepository() {
        val storeName = "$namespace.sqlite"
        try {
            StationDataAccess(context, storeName).use { data ->
                val home = data.loadHome()
                val snapshot = home.stations.snapshots.value
                val original = snapshot.catalog.byId.getValue("hz:101")
                val editor = StationReportEditor(drafts)
                val move = StationReport.existing(original, snapshot.revision).changeType(StationReportType.Move)
                editor.edit(move)
                editor.pickPoint()
                editor.finishPicking()
                assertEquals(move, editor.report)
                editor.pickPoint()
                editor.finishPicking(proposed)
                val ready = editor.report!!
                assertEquals(move.original, ready.original)
                assertEquals(move.reportId, ready.reportId)
                assertEquals(proposed, ready.proposed.point)
                val second = StationReport.missing(proposed, snapshot.revision)
                editor.edit(second)
                editor.close()
                val reopened = StationReportDrafts(local)
                assertEquals(setOf(second, ready), reopened.all().toSet())
                assertEquals(ready.issueBody(), reopened.get(move.reportId)!!.issueBody())
                assertNotNull(reopened.get(second.reportId)!!.validationMessage())
                reopened.remove(second.reportId)
                assertEquals(listOf(ready), reopened.all())
                assertSame(snapshot, home.stations.snapshots.value)
                assertEquals(original.point, snapshot.catalog.byId.getValue("hz:101").point)
                assertEquals(0L, data.revision().version)
            }
        } finally {
            context.deleteDatabase(storeName)
        }
    }
}
