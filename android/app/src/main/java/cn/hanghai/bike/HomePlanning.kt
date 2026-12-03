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
    val driving by lazy { DrivingNetwork.load(app) }
    val railway by lazy { RailNetwork(app.assets) }

    private var latest: HomeStationData? = null

    @Synchronized
    fun forStations(snapshot: StationSnapshot): HomeStationData =
        latest?.takeIf { it.snapshot === snapshot } ?: HomeStationData(this, snapshot).also { latest = it }
}

internal class HomeStationData(private val data: BikeData, val snapshot: StationSnapshot) {
    val map by lazy { data.map.withStations(snapshot) }
    private val bikes by lazy { Planner(snapshot.catalog, data.roads) }
    val planner by lazy { JourneyPlanner(snapshot.catalog, bikes, data.walks) }
    val mixedPlanner by lazy {
        MixedTaxiPlanner(
            bikes.outdoorStations,
            planner::plan,
            { point -> data.driving.meetingPoints(point) },
            { from, to -> data.walks.path(from, to, 600.0) },
            { from, to -> data.driving.routes(from, to) },
        )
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
    var taxiOptions by mutableStateOf<List<MixedOption>?>(null)
    val failures = mutableStateMapOf<Int, String>()
    var prices by mutableStateOf(listOf(0))
    var error by mutableStateOf<String?>(null)

    fun publish(write: HomePlanResults.() -> Unit): Boolean {
        if (revision != current()) return false
        write()
        return true
    }
}
