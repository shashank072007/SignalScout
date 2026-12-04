package com.signalscout.ui

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.signalscout.data.*
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource

private const val STYLE = """
{
 "version":8,
 "sources":{"scout":{"type":"geojson","data":{"type":"FeatureCollection","features":[]}}},
 "layers":[
 {"id":"base","type":"background","paint":{"background-color":"#e8f1f4"}},
 {"id":"cells","source":"scout","type":"fill","filter":["==","kind","cell"],
  "paint":{"fill-color":["get","color"],"fill-opacity":0.46,"fill-outline-color":["get","color"]}},
 {"id":"roads","source":"scout","type":"line","filter":["==","kind","road"],
  "paint":{"line-color":"#ffffff","line-width":5}},
 {"id":"route","source":"scout","type":"line","filter":["==","kind","route"],
  "paint":{"line-color":"#1748db","line-width":6}},
 {"id":"bearing","source":"scout","type":"line","filter":["==","kind","bearing"],
  "paint":{"line-color":"#1748db","line-width":3,"line-dasharray":[2,2]}},
 {"id":"accuracy","source":"scout","type":"fill","filter":["==","kind","accuracy"],
  "paint":{"fill-color":"#1748db","fill-opacity":0.16,"fill-outline-color":"#1748db"}},
 {"id":"samples","source":"scout","type":"circle","filter":["==","kind","sample"],
  "paint":{"circle-radius":3,"circle-color":"#344759","circle-stroke-color":"#ffffff","circle-stroke-width":1}},
 {"id":"user","source":"scout","type":"circle","filter":["==","kind","user"],
  "paint":{"circle-radius":8,"circle-color":"#1748db","circle-stroke-color":"#ffffff","circle-stroke-width":2}}
 ]
}
"""

private fun coords(point: Point) = JSONArray().put(point.lon).put(point.lat)
private fun line(points: List<Point>) = JSONArray().apply { points.forEach { put(coords(it)) } }

private fun feature(kind: String, type: String, coordinates: JSONArray, color: String = "") =
    JSONObject().put("type", "Feature")
        .put("geometry", JSONObject().put("type", type).put("coordinates", coordinates))
        .put("properties", JSONObject().put("kind", kind).put("color", color))

private fun overlay(cells: List<Cell>, samples: List<Observation>, region: Region?, user: Point?,
                    route: List<Point>, accuracy: Float?, directTarget: Point?): String {
    val features = JSONArray()
    val half = if (region?.synthetic == true) 0.00025 else 0.0025
    val visibleCells = cells.groupBy { it.point }.values.mapNotNull { readings ->
        readings.maxByOrNull { reading ->
            if (ageDays(reading.observed_at) <= 30) reading.score ?: -1 else -1
        }
    }
    visibleCells.forEach { cell ->
        val lat = cell.latitude
        val lon = cell.longitude
        val color = when {
            cell.score == null || ageDays(cell.observed_at) > 30 -> "#778493"
            cell.score >= 65 -> "#008870"
            cell.score >= 40 -> "#a87800"
            else -> "#bf3845"
        }
        val a = Point(lat - half, lon - half)
        val boundary = listOf(a, Point(lat - half, lon + half), Point(lat + half, lon + half), Point(lat + half, lon - half), a)
        features.put(feature("cell", "Polygon", JSONArray().put(line(boundary)), color))
    }
    samples.forEach { features.put(feature("sample", "Point", coords(Point(it.latitude, it.longitude)))) }
    if (region != null) {
        val nodes = region.roads
        region.edges.forEach { edge -> features.put(feature("road", "LineString", line(edge.map { nodes[it] }))) }
    }
    if (route.size > 1) features.put(feature("route", "LineString", line(route)))
    if (user != null) {
        if (accuracy != null && accuracy.isFinite() && accuracy > 0) {
            val ring = (0..32).map { user.offset(accuracy / 1000.0, it * 11.25) }
            features.put(feature("accuracy", "Polygon", JSONArray().put(line(ring))))
        }
        if (directTarget != null) features.put(feature("bearing", "LineString", line(listOf(user, directTarget))))
        features.put(feature("user", "Point", coords(user)))
    }
    return JSONObject().put("type", "FeatureCollection").put("features", features).toString()
}

@Composable
fun ScoutMap(modifier: Modifier, region: Region?, cells: List<Cell>, samples: List<Observation>,
             user: Point?, route: List<Point>, accuracy: Float?, directTarget: Point?, follow: Boolean) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = remember(context) { MapLibre.getInstance(context); MapView(context).apply { onCreate(null) } }
    var map by remember(view) { mutableStateOf<MapLibreMap?>(null) }
    var loaded by remember(view) { mutableStateOf<Style?>(null) }
    val data = remember(region, cells, samples, user, route, accuracy, directTarget) {
        overlay(cells, samples, region, user, route, accuracy, directTarget)
    }

    DisposableEffect(view, lifecycle) {
        val observer = LifecycleEventObserver { _, state ->
            when (state) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        var disposed = false
        view.getMapAsync { ready ->
            if (!disposed) {
                map = ready
                ready.setStyle(Style.Builder().fromJson(STYLE)) { if (!disposed) loaded = it }
            }
        }
        onDispose {
            disposed = true
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }

    LaunchedEffect(loaded, data) {
        loaded?.getSourceAs<GeoJsonSource>("scout")?.setGeoJson(data)
    }
    var centered by remember(view) { mutableStateOf(false) }
    val center = if (follow || region == null) user ?: region?.center else region.center
    LaunchedEffect(map, center, follow) {
        val ready = map ?: return@LaunchedEffect
        if (center != null && (follow || !centered)) {
            val camera = LatLng(center.lat, center.lon)
            ready.moveCamera(if (!centered) CameraUpdateFactory.newLatLngZoom(camera, if (region?.synthetic == true) 16.3 else 13.5)
                else CameraUpdateFactory.newLatLng(camera))
            centered = true
        }
    }
    AndroidView(factory = { view }, modifier = modifier)
}
