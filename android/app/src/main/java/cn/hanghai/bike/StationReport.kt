package cn.hanghai.bike

import android.content.ActivityNotFoundException
import android.net.Uri
import java.util.UUID
import kotlin.math.roundToInt
import org.json.JSONObject

internal enum class StationReportType(val code: String, val label: String) {
    Add("add", "新增"), Correct("correct", "纠错"), Move("move", "搬迁"), Retire("retire", "撤销")
}

internal data class ReportPoint(val lonE7: Int, val latE7: Int) {
    init {
        require(lonE7 in stationLonE7 && latE7 in stationLatE7)
    }

    fun geo() = GeoPoint(lonE7 / 1e7, latE7 / 1e7)

    companion object {
        fun from(point: GeoPoint): ReportPoint? {
            if (point.lon !in (stationLonE7.first / 1e7)..(stationLonE7.last / 1e7) ||
                point.lat !in (stationLatE7.first / 1e7)..(stationLatE7.last / 1e7)
            ) return null
            return ReportPoint((point.lon * 1e7).roundToInt(), (point.lat * 1e7).roundToInt())
        }
    }
}

internal data class ReportSite(val point: ReportPoint, val name: String, val number: String, val address: String) {
    fun json() = JSONObject().put("lon_e7", point.lonE7).put("lat_e7", point.latE7)
        .put("name", name).put("number", number.takeIf(String::isNotBlank) ?: JSONObject.NULL)
        .put("address", address)

    companion object {
        fun read(json: JSONObject) = ReportSite(
            ReportPoint(json.getInt("lon_e7"), json.getInt("lat_e7")), json.getString("name"),
            if (json.isNull("number")) "" else json.getString("number"), json.getString("address"),
        )
    }
}

internal fun Station.acceptsReport() = city == "杭州" && id.startsWith("hz:") && !inactive

internal data class StationReport(
    val reportId: String,
    val type: StationReportType,
    val revision: StationRevision,
    val stationId: String?,
    val original: ReportSite?,
    val proposed: ReportSite,
    val note: String = "",
) {
    init {
        require((type == StationReportType.Add) == (stationId == null))
        require((stationId == null) == (original == null))
    }

    fun validationMessage(): String? = when {
        type == StationReportType.Retire && note.isBlank() -> "请填写现场撤销依据。"
        type != StationReportType.Retire && proposed.name.isBlank() -> "请填写站名或附近路口、地标。"
        type == StationReportType.Move && proposed.point == original?.point -> "请在地图上选择搬迁后的新位置。"
        type == StationReportType.Correct && proposed == original && note.isBlank() -> "请修改待纠正的字段，或填写纠错说明。"
        else -> null
    }

    fun changeType(next: StationReportType): StationReport {
        require(original != null && next != StationReportType.Add)
        if (next == type) return this
        // A previous move pin must never silently become part of a name/number correction.
        return copy(type = next, proposed = proposed.copy(point = original.point))
    }

    private fun json() = JSONObject().put("schema_version", 1).put("report_id", reportId)
        .put("type", type.code).put("base_id", revision.baseId).put("base_version", revision.version)
        .put("station_id", stationId ?: JSONObject.NULL).put("crs", "WGS84")
        .put("original", original?.json() ?: JSONObject.NULL).put("proposed", proposed.json()).put("note", note)

    fun draftJson(): String = json().toString()

    fun issueBody(): String {
        require(validationMessage() == null)
        val fields = json()
        if (type == StationReportType.Retire) fields.put("proposed", JSONObject.NULL)
        return "杭州公共自行车站点${type.label}上报，请核对以下现场信息。坐标为 WGS84，经纬度各放大一千万倍。\n\n" +
            "```json\n${fields.toString()}\n```"
    }

    fun prefillUrl(): Uri? {
        val title = "杭州站点${type.label} · ${(original ?: proposed).name.lineSequence().first().take(64)}"
        val uri = issuePage.buildUpon().appendQueryParameter("title", title)
            .appendQueryParameter("body", issueBody()).build()
        return uri.takeIf { it.toString().toByteArray(Charsets.UTF_8).size <= 2000 }
    }

    companion object {
        val issuePage: Uri get() = Uri.parse("https://github.com/TwiceDrop/hanghai-bike-data/issues/new")

        fun missing(point: ReportPoint, revision: StationRevision) = StationReport(
            UUID.randomUUID().toString(), StationReportType.Add, revision, null, null, ReportSite(point, "", "", ""),
        )

        fun existing(station: Station, revision: StationRevision): StationReport {
            require(station.acceptsReport())
            val site = ReportSite(requireNotNull(ReportPoint.from(station.point)), station.name,
                station.number.orEmpty(), station.address)
            return StationReport(UUID.randomUUID().toString(), StationReportType.Correct, revision, station.id, site, site)
        }

        fun readDraft(text: String): StationReport {
            val json = JSONObject(text)
            require(json.getInt("schema_version") == 1 && json.getString("crs") == "WGS84")
            return StationReport(
                json.getString("report_id"), StationReportType.entries.first { it.code == json.getString("type") },
                StationRevision(json.getString("base_id"), json.getLong("base_version")),
                if (json.isNull("station_id")) null else json.getString("station_id"),
                json.optJSONObject("original")?.let(ReportSite::read), ReportSite.read(json.getJSONObject("proposed")),
                json.getString("note"),
            )
        }
    }
}

internal enum class ReportHandoff(val message: String) {
    Opened("已打开上报页面"), Offline("当前离线，草稿已保存，可点「复制上报内容」。"),
    CopyFailed("暂时无法复制，请稍后重试。"), NoBrowser("无法打开上报页面，可复制上报内容。"),
}

/** A long prefill is copied in full before opening a blank issue. Opening a URL is the last observable step. */
internal fun openReportPage(prefill: Uri?, online: Boolean, copy: () -> Boolean, launch: (Uri) -> Unit): ReportHandoff {
    if (!online) return ReportHandoff.Offline
    if (prefill == null && !copy()) return ReportHandoff.CopyFailed
    return try {
        launch(prefill ?: StationReport.issuePage)
        ReportHandoff.Opened
    } catch (_: ActivityNotFoundException) {
        ReportHandoff.NoBrowser
    } catch (_: SecurityException) {
        ReportHandoff.NoBrowser
    }
}
