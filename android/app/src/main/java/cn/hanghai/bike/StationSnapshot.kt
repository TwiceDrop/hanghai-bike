package cn.hanghai.bike

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class StationRevision(val baseId: String, val version: Long)

/** A complete view of one committed overlay applied to its original APK catalog. */
internal class StationSnapshot(base: Catalog, overlay: StoredStationOverlay) {
    val baseId = overlay.baseId
    val version = overlay.state.version
    val revision = StationRevision(baseId, version)
    val catalog: Catalog
    val hiddenBaseIds: Set<String>
    val published: Map<String, PublishedStation>

    init {
        val changes = overlay.changes
        hiddenBaseIds = changes.mapNotNullTo(mutableSetOf()) { it.id.takeIf(base.byId::containsKey) }
        published = buildMap {
            for ((id, station) in changes) if (station != null) put(id, station)
        }
        catalog = if (changes.isEmpty()) base else {
            val stations = LinkedHashMap(base.byId)
            for ((id, value) in changes) {
                if (value == null) {
                    // Retain historical base IDs (including the fixed transfer) as inactive.
                    stations[id]?.let { stations[id] = it.copy(inactive = true) }
                } else {
                    stations[id] = Station(
                        id, value.name, "杭州", GeoPoint(value.lonE7 / 1e7, value.latE7 / 1e7),
                        value.number, value.checked, value.sourceDate?.toString().orEmpty(), value.address, false,
                    )
                }
            }
            base.withStations(stations.values.toList())
        }
    }

    val overview = StationOverview(catalog.stations)

    fun resolve(place: Place, previousBaseId: String? = null): Place {
        // Numeric Hangzhou IDs are row numbers within one APK catalog.
        if (previousBaseId != null && previousBaseId != baseId &&
            place.stationId?.matches(legacyHangzhouId) == true
        ) return place.copy(stationId = null)
        return catalog.resolve(place)
    }
}

/** Construct and import on an I/O dispatcher. Readers can retain a snapshot across an entire query or plan. */
internal class StationRepository(private val base: Catalog, private val store: StationOverlayStore) {
    private val current = MutableStateFlow(StationSnapshot(base, store.load()))
    val snapshots: StateFlow<StationSnapshot> = current.asStateFlow()

    @Synchronized
    fun apply(manifest: StationManifest, path: String, payload: ByteArray): Boolean {
        val committed = store.apply(manifest, path, payload)
        val loaded = store.load()
        if (current.value.version != loaded.state.version) current.value = StationSnapshot(base, loaded)
        return committed
    }
}
