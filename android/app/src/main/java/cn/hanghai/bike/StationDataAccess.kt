package cn.hanghai.bike

import android.content.Context
import java.io.Closeable
import java.net.URI

/** Serializes the handoff between cold database updates and the first live station snapshot. */
internal class StationDataAccess(
    private val app: Context,
    databaseName: String = "station_overlay.sqlite",
) : Closeable {
    private val catalog by lazy { Catalog.load(app.assets) }
    private val store by lazy { StationOverlayStore(app, { catalog.byId.keys }, databaseName) }
    val updates by lazy {
        StationUpdateClient(
            this,
            app.getSharedPreferences("station_update_checks", Context.MODE_PRIVATE),
            app.resources.getStringArray(R.array.station_update_sources).map(::URI),
        )
    }

    @Volatile var home: BikeData? = null
        private set

    @Synchronized
    fun loadHome(): BikeData = home ?: BikeData(app, StationRepository(catalog, store)).also { home = it }

    @Synchronized
    fun revision(): StationRevision = home?.stations?.snapshots?.value?.revision ?: store.revision()

    @Synchronized
    fun apply(manifest: StationManifest, ref: StationPackageRef, bytes: ByteArray) {
        val live = home
        if (live == null) store.apply(manifest, ref.path, bytes)
        else live.stations.apply(manifest, ref.path, bytes)
    }

    override fun close() = store.close()

    companion object {
        private var instance: StationDataAccess? = null

        @Synchronized
        fun get(context: Context): StationDataAccess =
            instance ?: StationDataAccess(context.applicationContext).also { instance = it }
    }
}
