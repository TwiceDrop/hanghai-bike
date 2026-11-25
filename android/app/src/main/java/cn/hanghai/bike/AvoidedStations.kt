package cn.hanghai.bike

import android.content.Context

internal class AvoidedStations(context: Context) {
    private val prefs = context.getSharedPreferences("avoided_stations", Context.MODE_PRIVATE)

    fun all(): Set<String> = prefs.getStringSet("ids", emptySet()).orEmpty().toSet()

    fun toggle(stationId: String): Set<String> =
        synchronized(prefs) {
            val ids = all()
            write(if (stationId in ids) ids - stationId else ids + stationId)
        }

    fun set(stationId: String, avoided: Boolean): Set<String> =
        synchronized(prefs) {
            val ids = all()
            write(if (avoided) ids + stationId else ids - stationId)
        }

    fun clear(): Set<String> = synchronized(prefs) { write(emptySet()) }

    private fun write(ids: Set<String>): Set<String> {
        prefs.edit().putStringSet("ids", ids.toSet()).apply()
        return ids
    }
}

internal fun effectiveAvoided(
    permanent: Set<String>,
    session: Set<String>,
    transferIds: Set<String>,
) = (permanent + session) - transferIds
