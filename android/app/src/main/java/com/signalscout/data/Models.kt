package com.signalscout.data

import kotlinx.serialization.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.PriorityQueue
import java.util.TimeZone
import kotlin.math.*

const val DAY = 86_400_000L
val demoPoint = Point(12.9082569, 77.5665571)

data class Point(val lat: Double, val lon: Double) {
    fun distance(other: Point): Double {
        val a = sin(Math.toRadians(other.lat - lat) / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) *
            sin(Math.toRadians(other.lon - lon) / 2).pow(2)
        return 12742 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun bearingTo(other: Point): Double {
        val from = Math.toRadians(lat)
        val to = Math.toRadians(other.lat)
        val longitudeDelta = Math.toRadians(other.lon - lon)
        return (Math.toDegrees(atan2(sin(longitudeDelta) * cos(to),
            cos(from) * sin(to) - sin(from) * cos(to) * cos(longitudeDelta))) + 360) % 360
    }

    fun offset(distanceKm: Double, bearing: Double): Point {
        val angular = distanceKm / 6371
        val from = Math.toRadians(lat)
        val direction = Math.toRadians(bearing)
        val to = asin((sin(from) * cos(angular) + cos(from) * sin(angular) * cos(direction)).coerceIn(-1.0, 1.0))
        val delta = atan2(sin(direction) * sin(angular) * cos(from), cos(angular) - sin(from) * sin(to))
        return Point(Math.toDegrees(to), (lon + Math.toDegrees(delta) + 540) % 360 - 180)
    }

    fun preloadCenter() = Point(round(lat * 40) / 40, round(lon * 40) / 40)
}

private val utcThreadLocal = ThreadLocal.withInitial {
    SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
}

private fun utcFormat(): SimpleDateFormat = utcThreadLocal.get()!!

fun iso(time: Long) = utcFormat().format(Date(time)) + "Z"
fun ageDays(utc: String): Double = runCatching {
    (System.currentTimeMillis() - requireNotNull(utcFormat().parse(utc.take(19))).time) / DAY.toDouble()
}.getOrDefault(Double.POSITIVE_INFINITY).coerceAtLeast(0.0)

@Serializable
data class Observation(
    val id: String, val latitude: Double, val longitude: Double, val operator: String,
    val technology: String, val dbm: Int? = null, val accuracy_m: Float, val observed_at: String,
    val source: String = "device",
)

@Serializable
data class Cell(
    val id: String, val latitude: Double, val longitude: Double, val operator: String,
    val score: Int?, val confidence: String, val count: Int, val observed_at: String,
    val mean_dbm: Int?, val source: String = "device", val kind: String = "historical",
) {
    val point get() = Point(latitude, longitude)
}

@Serializable
data class Region(
    val schema_version: Int, val synthetic: Boolean, val latitude: Double, val longitude: Double,
    val radius_km: Double, val cells: List<Cell>, val observations: List<Observation>,
    val nodes: List<List<Double>>, val edges: List<List<Int>>,
) {
    val center get() = Point(latitude, longitude)
    val roads get() = nodes.mapNotNull { if (it.size >= 2) Point(it[0], it[1]) else null }
}

data class Candidate(val cell: Cell, val distance: Double)

data class RouteResult(
    val points: List<Point>,
    val distanceKm: Double = 0.0,
    val failureReason: String? = null,
)

data class OfflineReadiness(
    val hasTelemetry: Boolean,
    val hasCells: Boolean,
    val hasWalkingGraph: Boolean,
    val graphComponents: Int,
    val isFresh: Boolean,
    val ageHours: Long?,
    val originNearGraph: Boolean,
) {
    val summary: String get() = when {
        !hasTelemetry && !hasCells && !hasWalkingGraph -> "No offline package cached for this location"
        !isFresh -> "Cached data is older than 7 days · refresh when online"
        hasWalkingGraph && !originNearGraph -> "Telemetry cached · current position is >60 m from mapped paths"
        hasWalkingGraph && (hasTelemetry || hasCells) -> "Telemetry and offline walking paths ready"
        hasTelemetry || hasCells -> "Telemetry cached · no offline walking paths cached"
        else -> "Walking paths cached · no signal telemetry in this area"
    }
}

const val OFFLINE_SEARCH_KM = 1.0
const val MAX_SNAP_KM = 0.06

fun nearestStrongSignal(cells: List<Cell>, origin: Point, operator: String): Candidate? =
    cells.asSequence()
        .filter { it.operator.equals(operator, ignoreCase = true) }
        .filter { (it.score ?: 0) >= 65 && it.count >= 3 && ageDays(it.observed_at) <= 7 }
        .map { Candidate(it, origin.distance(it.point)) }
        .filter { it.distance <= OFFLINE_SEARCH_KM }
        .minWithOrNull(compareBy<Candidate> { it.distance }.thenByDescending { it.cell.score })

fun recommend(cells: List<Cell>, origin: Point?, operator: String?): List<Candidate> {
    if (origin == null) return emptyList()
    return cells.asSequence()
        .filter { (operator == null || it.operator == operator) && (it.score ?: 0) >= 45 && ageDays(it.observed_at) <= 30 }
        .map { Candidate(it, origin.distance(it.point)) }.filter { it.distance <= 5 }
        .sortedByDescending {
            (it.cell.score ?: 0) - 6 * it.distance - ageDays(it.cell.observed_at) +
                if (it.cell.confidence == "higher") 8 else 0
        }.take(20).toList()
}

fun graphComponentCount(region: Region?): Int {
    if (region == null || region.nodes.isEmpty() || region.edges.isEmpty()) return 0
    val n = region.nodes.size
    val links = Array(n) { mutableListOf<Int>() }
    for (edge in region.edges) {
        if (edge.size < 2) continue
        val a = edge[0]
        val b = edge[1]
        if (a in 0 until n && b in 0 until n && a != b) {
            links[a].add(b)
            links[b].add(a)
        }
    }
    val visited = BooleanArray(n)
    var components = 0
    val queue = ArrayDeque<Int>()
    for (i in 0 until n) {
        if (visited[i] || links[i].isEmpty()) continue
        components++
        visited[i] = true
        queue.addLast(i)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (nxt in links[cur]) {
                if (!visited[nxt]) {
                    visited[nxt] = true
                    queue.addLast(nxt)
                }
            }
        }
    }
    return components
}

fun evaluateReadiness(region: Region?, checkedAtMs: Long?, origin: Point?): OfflineReadiness {
    if (region == null) {
        return OfflineReadiness(false, false, false, 0, false, null, false)
    }
    val hasGraph = region.nodes.isNotEmpty() && region.edges.isNotEmpty()
    val ageHrs = checkedAtMs?.let { ((System.currentTimeMillis() - it) / 3_600_000L).coerceAtLeast(0L) }
    val fresh = ageHrs == null || ageHrs <= 7 * 24L
    val nearGraph = hasGraph && origin != null && region.roads.any { it.distance(origin) <= MAX_SNAP_KM }
    return OfflineReadiness(
        hasTelemetry = region.observations.isNotEmpty(),
        hasCells = region.cells.isNotEmpty(),
        hasWalkingGraph = hasGraph,
        graphComponents = if (hasGraph) graphComponentCount(region) else 0,
        isFresh = fresh,
        ageHours = ageHrs,
        originNearGraph = nearGraph,
    )
}

/** Offline walking route with multi-candidate snapping and failure diagnostics. */
fun routeWithStatus(region: Region?, start: Point?, end: Point?): RouteResult {
    if (region == null || region.nodes.isEmpty() || region.edges.isEmpty()) {
        return RouteResult(emptyList(), failureReason = "No cached walking paths in this area")
    }
    if (start == null) return RouteResult(emptyList(), failureReason = "Current position unavailable")
    if (end == null) return RouteResult(emptyList(), failureReason = "No destination selected")
    val nodes = region.roads
    if (nodes.isEmpty()) return RouteResult(emptyList(), failureReason = "Cached walking graph is empty")

    val startCandidates = nodes.indices
        .map { it to nodes[it].distance(start) }
        .filter { it.second <= MAX_SNAP_KM }
        .sortedBy { it.second }
        .take(5)
    if (startCandidates.isEmpty()) {
        return RouteResult(emptyList(), failureReason = "Your position is more than 60 m from mapped walking paths")
    }

    val endCandidates = nodes.indices
        .map { it to nodes[it].distance(end) }
        .filter { it.second <= MAX_SNAP_KM }
        .sortedBy { it.second }
        .take(5)
    if (endCandidates.isEmpty()) {
        return RouteResult(emptyList(), failureReason = "Destination is more than 60 m from mapped walking paths")
    }

    if (start.distance(end) <= 0.02 || (startCandidates.first().first == endCandidates.first().first && startCandidates.size == 1 && endCandidates.size == 1)) {
        return RouteResult(emptyList(), failureReason = "Already within 20 m of destination")
    }

    val links = Array(nodes.size) { mutableListOf<Int>() }
    for (edge in region.edges) {
        if (edge.size < 2) continue
        val a = edge[0]
        val b = edge[1]
        if (a in nodes.indices && b in nodes.indices && a != b) {
            links[a].add(b)
            links[b].add(a)
        }
    }

    val costs = DoubleArray(nodes.size) { Double.POSITIVE_INFINITY }
    val previous = IntArray(nodes.size) { -1 }
    val pending = PriorityQueue(compareBy<Pair<Int, Double>> { it.second })
    for ((nodeIdx, snapDist) in startCandidates) {
        if (snapDist < costs[nodeIdx]) {
            costs[nodeIdx] = snapDist
            pending.add(nodeIdx to snapDist)
        }
    }

    val targetMap = endCandidates.toMap()
    val settledTargets = mutableSetOf<Int>()
    while (pending.isNotEmpty()) {
        val (current, distance) = pending.remove()
        if (distance != costs[current]) continue
        if (current in targetMap) {
            settledTargets.add(current)
            if (settledTargets.size == targetMap.size) break
        }
        for (next in links[current]) {
            val cost = distance + nodes[current].distance(nodes[next])
            if (cost < costs[next]) {
                costs[next] = cost
                previous[next] = current
                pending.add(next to cost)
            }
        }
    }

    val bestEnd = endCandidates
        .filter { costs[it.first].isFinite() }
        .minByOrNull { costs[it.first] + it.second }
        ?.first
        ?: return RouteResult(emptyList(), failureReason = "Mapped walking paths are disconnected between start and destination")

    val path = generateSequence(bestEnd) { previous[it].takeIf { parent -> parent >= 0 } }
        .map { nodes[it] }.toList().asReversed()
    if (path.size < 2) {
        return RouteResult(emptyList(), failureReason = "Already at the nearest mapped path node")
    }
    val totalKm = path.zipWithNext { a, b -> a.distance(b) }.sum()
    return RouteResult(path, totalKm, null)
}

/** Offline walking route. Both endpoints must be close to mapped paths. */
fun route(region: Region?, start: Point?, end: Point?): List<Point> =
    routeWithStatus(region, start, end).points
