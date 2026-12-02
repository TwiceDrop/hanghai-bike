package cn.hanghai.bike

import android.content.Context

internal class StationReportDrafts(context: Context) {
    private val prefs = context.getSharedPreferences("station_report_drafts", Context.MODE_PRIVATE)

    fun save(report: StationReport) {
        prefs.edit().putString(report.reportId, report.draftJson()).apply()
    }

    fun get(id: String): StationReport? = try {
        prefs.getString(id, null)?.let(StationReport::readDraft)?.takeIf { it.reportId == id }
    } catch (_: Exception) {
        null
    }

    fun all() = prefs.all.keys.sorted().mapNotNull(::get)

    fun remove(id: String) = prefs.edit().remove(id).apply()
}
