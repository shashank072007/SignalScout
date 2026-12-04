package com.signalscout.data

import org.junit.Assert.*
import org.junit.Test

class OfflineTest {
    @Test fun nearestStrongSignalRequiresFreshLocalEvidenceForTheSameCarrier() {
        val origin = demoPoint
        val entries = listOf(
            cell("weak", origin.lon + 0.001, 40, 0),
            cell("old", origin.lon + 0.002, 95, 8),
            cell("other carrier", origin.lon + 0.003, 95, 0, "Other"),
            cell("closest eligible", origin.lon + 0.004, 70, 0),
            cell("stronger but farther", origin.lon + 0.006, 95, 0),
            cell("outside radius", origin.lon + 0.012, 100, 0),
        )
        assertEquals("closest eligible", nearestStrongSignal(entries, origin, "demo")?.cell?.id)
        assertNull(nearestStrongSignal(entries, origin, "Unknown"))
        assertNull(nearestStrongSignal(entries.takeLast(1), origin, "Demo"))
    }

    @Test fun liveGuidanceUpdatesDistanceAndBearing() {
        val target = Point(0.0, -179.99)
        val first = Point(0.0, 179.98)
        val closer = Point(0.0, 179.99)
        assertEquals(90.0, first.bearingTo(target), 0.01)
        assertTrue(closer.distance(target) < first.distance(target))
        assertEquals(0.05, closer.distance(closer.offset(0.05, 90.0)), 0.0001)
    }

    private fun cell(id: String, longitude: Double, score: Int?, age: Long, operator: String = "Demo") =
        Cell(id, demoPoint.lat, longitude, operator, score, "limited", 5,
            iso(System.currentTimeMillis() - age * DAY), -85)

    @Test fun recommendationsNeedFreshEvidenceAndRespectOperator() {
        val cached = listOf(
            cell("Stale", demoPoint.lon + 0.005, 100, 40),
            cell("Empty", demoPoint.lon + 0.005, null, 0),
            cell("Farther", demoPoint.lon + 0.03, 75, 0),
            cell("Closer", demoPoint.lon + 0.005, 75, 0),
            cell("Other", demoPoint.lon + 0.005, 100, 0, "Other"),
        )
        assertEquals(listOf("Closer", "Farther"), recommend(cached, demoPoint, "Demo").map { it.cell.id })
        assertTrue(recommend(cached, null, null).isEmpty())
    }

    @Test fun offlineRouterUsesConnectedRoads() {
        val region = Region(1, true, demoPoint.lat, demoPoint.lon, 5.0, emptyList(), emptyList(),
            listOf(listOf(12.9725, 77.5925), listOf(12.9725, 77.5975), listOf(12.9775, 77.5975),
                listOf(12.9775, 77.615)), listOf(listOf(0, 1), listOf(1, 2)))
        assertEquals(region.roads.take(3), route(region, region.roads.first(), region.roads[2]))
        assertTrue(route(region, region.roads.first(), region.roads.last()).isEmpty())
        assertTrue(route(region, Point(0.0, 0.0), region.roads[2]).isEmpty())
    }
}
