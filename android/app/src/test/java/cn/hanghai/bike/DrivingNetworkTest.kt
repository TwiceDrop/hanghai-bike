package cn.hanghai.bike

import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class DrivingNetworkTest {
    private val start = GeoPoint(120.0003, 30.3020)
    private val upper = GeoPoint(120.0020, 30.3033)
    private val lower = GeoPoint(120.0021, 30.3006)
    private val middle = GeoPoint(120.0020, 30.3020)
    private val end = GeoPoint(120.0038, 30.3020)
    private val points = listOf(start, upper, lower, middle, end)

    private fun graph(forbidUpper: Boolean = false): DrivingNetwork {
        // Three genuinely distinct lanes, all one-way. The straighter lane is slower.
        val edges =
            listOf(
                listOf(1 to 5, 2 to 4, 3 to 1),
                listOf(4 to 5),
                listOf(4 to 4),
                listOf(4 to 1),
                emptyList(),
            )
        val edgeCount = edges.sumOf { it.size }
        val bytes =
            ByteBuffer.allocate(
                28 + (points.size + 1) * 12 + edgeCount * 4 + if (forbidUpper) 12 else 0
            )
        bytes.putInt(0x48444331).putInt(1).putInt(points.size).putInt(edgeCount)
        bytes.putInt((24000 shl 16) or 6060).putInt(0).putInt(points.size)
        var offset = 0
        for ((id, point) in points.withIndex()) {
            bytes.putInt((point.lon * 1e6).toInt()).putInt((point.lat * 1e6).toInt())
            bytes.putInt(offset)
            offset += edges[id].size
        }
        bytes.putInt(0).putInt(0).putInt(offset)
        edges.flatten().forEach { (to, speed) -> bytes.putInt((to shl 3) or speed) }
        if (forbidUpper) bytes.putInt(1).putInt(0).putInt(4)
        bytes.flip()
        return DrivingNetwork.read(bytes)
    }

    @Test
    fun materializesDifferentRoadsAndUsesTheirMileageAndRoadSpeeds() {
        val roads = graph().routes(start, end)
        assertEquals(3, roads.size)
        assertEquals("最快", roads.first().title)
        assertEquals("里程较短", roads[1].title)
        assertTrue(roads[0].metres > roads[1].metres)
        assertTrue(roads[0].seconds < roads[1].seconds)
        assertEquals(3, roads.map { it.points }.distinct().size)
        roads.forEach { drive ->
            assertTrue(drive.offline)
            assertEquals(
                drive.points.zipWithNext().sumOf { (a, b) -> a.distanceTo(b) },
                drive.metres.toDouble(),
                .51,
            )
        }
    }

    @Test
    fun refusesReverseTravelAndAvoidsForbiddenTurn() {
        assertTrue(graph().routes(end, start).isEmpty())
        assertTrue(graph().routes(start, GeoPoint(120.06, 30.31)).isEmpty())
        val remaining = graph(forbidUpper = true).routes(start, end)
        assertEquals(2, remaining.size)
        assertTrue(remaining.none { route -> route.points.any { it.distanceTo(upper) < 1.0 } })
    }
}
