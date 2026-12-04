package com.signalscout.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.signalscout.data.*
import java.util.Locale

fun number(amount: Double, digits: Int = 2): String = "%.${digits}f".format(Locale.US, amount)

@Composable
fun NavigationReadout(origin: Point?, target: Point?, route: List<Point>, demo: Boolean,
                      failureReason: String? = null) {
    if (origin == null || target == null) return
    if (!demo && route.size > 1) {
        val remaining = route.zipWithNext { a, b -> a.distance(b) }.sum()
        Text("${number(remaining)} km along mapped walking paths")
        Text("Offline OpenStreetMap route polyline. Verify gates and path access on the ground.")
        return
    }
    if (demo) {
        if (route.size > 1) {
            val remaining = route.zipWithNext { a, b -> a.distance(b) }.sum()
            Text("${number(remaining)} km remaining on the synthetic route")
        } else {
            Text(if (origin.distance(target) <= 0.05) "Demo destination reached" else failureReason ?: "No synthetic route at this position")
        }
        return
    }
    val bearing = origin.bearingTo(target)
    val compass = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    val direction = compass[((bearing + 22.5) / 45).toInt() % compass.size]
    val distance = origin.distance(target)
    Text(if (distance >= 0.02) "${number(distance)} km straight line · $direction ${number(bearing, 0)}°"
        else "Within 20 m of the destination based on current GPS")
    Text(failureReason?.let { "$it · showing straight-line guidance only." }
        ?: "Straight-line guidance only. Follow safe roads and paths.")
}

@Composable
fun DestinationEditor(target: Point?, select: (Point?) -> Unit) {
    var lat by remember(target) { mutableStateOf(target?.lat?.toString().orEmpty()) }
    var lon by remember(target) { mutableStateOf(target?.lon?.toString().orEmpty()) }
    val latitude = lat.trim().toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
    val longitude = lon.trim().toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
    OutlinedTextField(lat, { lat = it }, label = { Text("Destination latitude") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    OutlinedTextField(lon, { lon = it }, label = { Text("Destination longitude") }, singleLine = true,
        modifier = Modifier.fillMaxWidth())
    Button(enabled = latitude != null && longitude != null, onClick = {
        if (latitude != null && longitude != null) select(Point(latitude, longitude))
    }) { Text("Set destination") }
    if (target != null) OutlinedButton(onClick = { select(null) }) { Text("Clear destination") }
}

@Composable
fun Section(title: String, description: String) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun Panel(title: String, body: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            body()
        }
    }
}

@Composable
fun Toggle(title: String, detail: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(detail, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
fun OperatorFilter(operators: List<String>, selected: String?, update: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text(selected ?: "All operators") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("All operators") }, onClick = { update(null); open = false })
            operators.forEach { name ->
                DropdownMenuItem(text = { Text(name) }, onClick = { update(name); open = false })
            }
        }
    }
}

@Composable
fun Recommendations(items: List<Candidate>, routeAvailable: (Candidate) -> Boolean,
                    select: (Candidate, Boolean) -> Unit) {
    if (items.isEmpty()) Text("No recent, sufficiently supported cells within 5 km for this filter.")
    items.take(8).forEach { entry ->
        val cell = entry.cell
        Panel("${cell.operator} · ${number(entry.distance, 1)} km") {
            Text("Historical score ${cell.score}/100 · ${cell.confidence} evidence")
            Text("${cell.mean_dbm?.let { "$it dBm" } ?: "Signal unavailable"} · ${cell.count} observations")
            Text("Latest supporting reading: ${cell.observed_at.take(16).replace('T', ' ')} UTC")
            if (routeAvailable(entry)) Button(onClick = { select(entry, true) }) { Text("View offline route") }
            else Text("Offline road graph unavailable at these endpoints", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { select(entry, false) }) { Text("Set journey destination") }
        }
    }
}

@Composable
fun SettingsScreen(prefs: Preferences, allowed: Boolean, permission: () -> Unit,
                   preferences: (Preferences) -> Unit, clear: () -> Unit,
                   removeQueue: () -> Unit, bytes: Long, pending: Int,
                   saveEndpoint: (String) -> Unit) {
    Section("Settings", "Control permissions, storage, downloads and contributions.")
    Panel("Permissions and privacy") {
        Text(if (allowed) "Location permission granted" else "Location permission not granted")
        if (!allowed) OutlinedButton(onClick = permission) { Text("Request location permission") }
        Toggle("Contribute manual samples",
            "Save a sample only when you tap Save sample. Sync shares precise coordinates, time, operator and radio strength with the server.", prefs.contribute) {
            preferences(prefs.copy(contribute = it))
        }
        Text("SignalScout stores no subscriber ID, device ID, phone number or continuous route history. Pending samples expire after 30 days.")
        Text("$pending pending samples")
        OutlinedButton(onClick = removeQueue, enabled = pending > 0) { Text("Delete pending samples") }
    }
    Panel("Download preferences") {
        Toggle("Smart Standby", "Check your location periodically with the app visible.", prefs.standby) {
            preferences(prefs.copy(standby = it))
        }
        Toggle("Automatic preload", "Prepare nearby data in standby and ahead during a journey.", prefs.auto) {
            preferences(prefs.copy(auto = it))
        }
        Toggle("Wi-Fi-only transfers", "Use Wi-Fi for scheduled downloads and uploads.", prefs.wifi) {
            preferences(prefs.copy(wifi = it))
        }
        Text("Storage budget: ${prefs.limitMb} MB · ${number(bytes / 1024.0, 1)} KB cached package data")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(5, 10, 25).forEach { mb ->
                FilterChip(selected = mb == prefs.limitMb, onClick = {
                    preferences(prefs.copy(limitMb = mb))
                }, label = { Text("$mb MB") })
            }
        }
        OutlinedButton(onClick = clear, enabled = bytes > 0) { Text("Clear regional cache") }
    }
    Panel("Backend and data use") {
        var endpoint by remember(prefs.endpoint) { mutableStateOf(prefs.endpoint) }
        OutlinedTextField(endpoint, { endpoint = it }, label = { Text("Backend base URL") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = { saveEndpoint(endpoint) }) { Text("Save backend URL") }
        Text("Regional requests share the selected region center. Transfers use HTTPS or the local USB development tunnel.")
    }
    Panel("About SignalScout") {
        Text("Find connectivity when you need it most.")
        Text("Limited-area prototype. Sample data and demo signal readings are synthetic.")
    }
}
