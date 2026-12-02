package cn.hanghai.bike

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

/** App-scoped disk assets. Only the station-dependent views and planner belong to an edition. */
internal class BikeData(private val app: Context, val stations: StationRepository) {
    val map by lazy { CityMap.open(app) }
    val roads by lazy { RoadNetwork.load(app) }
    val walks by lazy { WalkNetwork.load(app) }
    val railway by lazy { RailNetwork(app.assets) }

    private var latest: HomeStationData? = null

    @Synchronized
    fun forStations(snapshot: StationSnapshot): HomeStationData =
        latest?.takeIf { it.snapshot === snapshot } ?: HomeStationData(this, snapshot).also { latest = it }

    companion object {
        @Volatile
        var loaded: BikeData? = null
            private set

        @Synchronized
        fun load(context: Context): BikeData {
            loaded?.let { return it }
            val app = context.applicationContext
            val base = Catalog.load(app.assets)
            val repository = StationRepository(base, StationOverlayStore(app, base.byId.keys))
            return BikeData(app, repository).also { loaded = it }
        }
    }
}

internal class HomeStationData(data: BikeData, val snapshot: StationSnapshot) {
    val map by lazy { data.map.withStations(snapshot) }
    val planner by lazy {
        JourneyPlanner(snapshot.catalog, Planner(snapshot.catalog, data.roads), data.walks)
    }
}

internal class PinnedTrip(
    val stations: HomeStationData,
    val origin: Place,
    val destination: Place,
    val results: HomePlanResults,
)

/** Keep the executing trip through backgrounding and Activity recreation. The timer owns its own clock. */
internal class HomeTripSession : ViewModel() {
    var pinned by mutableStateOf<PinnedTrip?>(null)
        private set

    fun pin(stations: HomeStationData, journey: Journey, results: HomePlanResults) {
        if (pinned == null) pinned = PinnedTrip(stations, journey.origin, journey.destination, results)
    }

    fun replan() { pinned = null }
}

/** One origin/destination, settings and station revision. Only the initiating Main coroutine writes. */
internal class HomePlanResults(val revision: StationRevision, private val current: () -> StationRevision) {
    val plans = mutableStateMapOf<Int, Journey>()
    val failures = mutableStateMapOf<Int, String>()
    var prices by mutableStateOf(listOf(0))
    var error by mutableStateOf<String?>(null)

    fun publish(write: HomePlanResults.() -> Unit): Boolean {
        if (revision != current()) return false
        write()
        return true
    }
}
