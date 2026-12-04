package com.signalscout.ui

import android.Manifest
import android.content.Intent
import android.location.Location
import android.os.Build
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.signalscout.data.*
import com.signalscout.device.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val tabs = listOf("Home", "Map", "Preload", "Journey", "Offline", "Settings")

@Composable
fun ScoutApp() {
    val context = LocalContext.current
    val repo = remember(context) { ScoutRepository.get(context) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val work = remember(context) { WorkManager.getInstance(context) }
    val connection = remember(context) { connections(context) }.collectAsStateWithLifecycle(link(context)).value
    val cached = repo.regions.collectAsStateWithLifecycle(emptyList()).value
    val pending = repo.pending.collectAsStateWithLifecycle(0).value
    val tracking = JourneyService.active.collectAsStateWithLifecycle().value
    val journeyFix = JourneyService.position.collectAsStateWithLifecycle().value
    val jobs = remember(work) { work.getWorkInfosByTagFlow(ScoutWork.TAG) }
        .collectAsStateWithLifecycle(emptyList()).value
    var preferences by remember { mutableStateOf(repo.settings.read()) }
    var tab by rememberSaveable { mutableStateOf(0) }
    var demo by rememberSaveable { mutableStateOf(false) }
    var demoLat by rememberSaveable { mutableStateOf(demoPoint.lat) }
    var demoLon by rememberSaveable { mutableStateOf(demoPoint.lon) }
    var follow by rememberSaveable { mutableStateOf(true) }
    var showTraiMap by rememberSaveable { mutableStateOf(false) }
    var simulatedOffline by rememberSaveable { mutableStateOf(false) }
    var operator by rememberSaveable { mutableStateOf<String?>(null) }
    var allowed by remember { mutableStateOf(hasLocation(context)) }
    var fix by remember { mutableStateOf<Location?>(null) }
    var signal by remember { mutableStateOf(Radio(null, null, null)) }
    var locating by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var targetLat by rememberSaveable { mutableStateOf<Double?>(null) }
    var targetLon by rememberSaveable { mutableStateOf<Double?>(null) }
    val target = targetLat?.let { lat -> targetLon?.let { lon -> Point(lat, lon) } }
    var clock by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    val deviceFix = journeyFix ?: fix
    val fixAge = deviceFix?.let { ((clock - it.elapsedRealtimeNanos / 1_000_000) / 1_000).coerceAtLeast(0) }
    val currentFix = deviceFix?.takeIf { allowed && fixAge != null && fixAge <= 30 }
    val position = currentFix?.point()
    val origin = if (demo) Point(demoLat, demoLon) else position
    val online = connection.online && !simulatedOffline
    val activePackages = cached.filter { (_, region) ->
        region.synthetic == demo && origin?.let { it.distance(region.center) <= region.radius_km } == true
    }
    val selected = activePackages.minByOrNull { (_, region) -> origin?.distance(region.center) ?: 0.0 }
    val cellList = remember(activePackages) { activePackages.flatMap { it.second.cells }.distinctBy { it.id } }
    val operators = remember(cellList) { cellList.map { it.operator }.distinct().sorted() }
    val filtered = remember(cellList, operator) { cellList.filter { operator == null || it.operator == operator } }
    val samples = remember(activePackages, operator) {
        activePackages.flatMap { it.second.observations }.distinctBy { it.id }
            .filter { operator == null || it.operator == operator }
    }
    val region = selected?.second
    val routingRegion = activePackages.asSequence().map { it.second }
        .filter { it.edges.isNotEmpty() }
        .minByOrNull { origin?.distance(it.center) ?: 0.0 }
    val advice = remember(filtered, origin, operator) { recommend(filtered, origin, operator) }
    val routeResult by produceState(RouteResult(emptyList()), routingRegion, origin, target) {
        value = withContext(Dispatchers.Default) { routeWithStatus(routingRegion, origin, target) }
    }
    val path = routeResult.points
    val readiness = remember(routingRegion, region, selected, origin) {
        evaluateReadiness(routingRegion ?: region, selected?.first?.checkedAt, origin)
    }
    val airplaneMode = isAirplaneModeOn(context)
    val fineLocation = hasFineLocation(context)
    val bytes = cached.sumOf { it.first.bytes }
    val snackbar = remember { SnackbarHostState() }
    val preloadCenter = position?.takeIf { currentFix?.hasAccuracy() == true && currentFix.accuracy <= 100 }?.preloadCenter()

    fun acceptFix(location: Location) {
        if (location.elapsedRealtimeNanos >= (fix?.elapsedRealtimeNanos ?: 0)) fix = location
        clock = android.os.SystemClock.elapsedRealtime()
    }

    suspend fun refresh() {
        allowed = hasLocation(context)
        if (!allowed) return
        locating = true
        try {
            currentLocation(context)?.let { acceptFix(it) }
            signal = withContext(Dispatchers.IO) { radio(context, refreshCells = true) }
        } finally {
            locating = false
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = hasLocation(context)
        if (allowed) scope.launch { refresh() }
        else message = "Location permission denied. The synthetic demo remains available."
    }
    fun askLocation() = permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))

    fun setDemo(enabled: Boolean) {
        demo = enabled
        demoLat = demoPoint.lat
        demoLon = demoPoint.lon
        simulatedOffline = false
        operator = null
        targetLat = null
        targetLon = null
        follow = true
    }

    fun selectTarget(point: Point?) {
        targetLat = point?.lat
        targetLon = point?.lon
        if (tracking && !demo) {
            val intent = Intent(context, JourneyService::class.java)
            if (point != null) intent.putExtra("lat", point.lat).putExtra("lon", point.lon)
            context.startService(intent)
        }
    }

    fun openGoogle(uri: android.net.Uri) {
        val intent = Intent(Intent.ACTION_VIEW, uri)
        try {
            context.startActivity(Intent(intent).setPackage("com.google.android.apps.maps"))
        } catch (_: android.content.ActivityNotFoundException) {
            try { context.startActivity(intent) }
            catch (_: android.content.ActivityNotFoundException) { message = "Google Maps is unavailable" }
        }
    }

    fun openGoogleDirections(point: Point, mode: String) {
        val uri = android.net.Uri.parse("https://www.google.com/maps/dir/").buildUpon()
            .appendQueryParameter("api", "1")
            .appendQueryParameter("destination", "${point.lat},${point.lon}")
            .appendQueryParameter("travelmode", mode)
            .appendQueryParameter("dir_action", "navigate").build()
        openGoogle(uri)
    }

    @Composable
    fun GoogleDirections(point: Point?) {
        if (point == null || demo) return
        if (online) {
            Button(onClick = { openGoogleDirections(point, "walking") }) { Text("Walk with Google Maps") }
        } else {
            Text("Google Maps walking directions need internet. Offline driving requires an area downloaded in Google Maps.")
        }
        OutlinedButton(onClick = { openGoogleDirections(point, "driving") }) { Text("Drive with Google Maps") }
    }

    fun startJourney() {
        try {
            val intent = Intent(context, JourneyService::class.java)
            if (!demo && target != null) intent.putExtra("lat", target.lat).putExtra("lon", target.lon)
            ContextCompat.startForegroundService(context, intent)
        } catch (_: RuntimeException) {
            message = "Journey could not start. Check location permission and services."
        }
    }

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        startJourney()
    }
    fun journey() {
        if (tracking) {
            context.stopService(Intent(context, JourneyService::class.java))
            return
        }
        if (!hasLocation(context)) {
            askLocation()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startJourney()
        }
    }

    fun update(updated: Preferences) {
        val old = preferences
        preferences = updated
        repo.settings.write(updated)
        if (!updated.auto) work.cancelUniqueWork("auto-preload")
        if (old.endpoint != updated.endpoint || old.wifi != updated.wifi) {
            work.cancelAllWorkByTag(ScoutWork.TAG)
            work.cancelUniqueWork("sync")
        }
        if (old.endpoint != updated.endpoint || !updated.contribute) scope.launch { repo.clearSamples() }
        ScoutWork.schedule(context)
        if (old.limitMb != updated.limitMb) scope.launch { repo.trim(updated.limitMb) }
    }

    LaunchedEffect(message) {
        if (message.isNotEmpty()) {
            snackbar.showSnackbar(message)
            message = ""
        }
    }
    LaunchedEffect(repo) { repo.expireSamples() }
    val preciseView = tab == 0 || (!demo && tab in listOf(1, 3, 4))
    LaunchedEffect(lifecycle, allowed, preferences.standby, tracking, preciseView, demo) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            allowed = hasLocation(context)
            if (allowed && !tracking) {
                if (preciseView || (preferences.standby && !demo)) {
                    locationUpdates(context, preciseView).collect { acceptFix(it) }
                }
            }
        }
    }
    LaunchedEffect(lifecycle, allowed) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var reading = 0
            while (true) {
                allowed = hasLocation(context)
                signal = withContext(Dispatchers.IO) { radio(context, refreshCells = reading++ % 3 == 0) }
                delay(5_000)
            }
        }
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { clock = android.os.SystemClock.elapsedRealtime(); delay(1_000) }
        }
    }
    LaunchedEffect(journeyFix) {
        journeyFix?.let { acceptFix(it) }
    }
    LaunchedEffect(online, preloadCenter, demo, tracking, preferences) {
        if (online && preloadCenter != null && !demo && !tracking && preferences.auto && preferences.standby) {
            ScoutWork.preload(context, preloadCenter, demo = false, manual = false)
        }
    }
    LaunchedEffect(online, preferences) {
        if (online) ScoutWork.schedule(context)
    }
    BackHandler(tab != 0) { tab = 0 }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { insets ->
        Column(Modifier.padding(insets)) {
            Surface(color = MaterialTheme.colorScheme.primary) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("SignalScout", style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onPrimary)
                    Text(if (online) "ONLINE" else if (!simulatedOffline && connection.connected) "LIMITED NETWORK" else "OFFLINE MODE",
                        color = MaterialTheme.colorScheme.onPrimary)
                }
            }
            PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 12.dp) {
                tabs.forEachIndexed { index, title ->
                    Tab(selected = index == tab, onClick = { tab = index }, text = { Text(title) })
                }
            }
            key(tab) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (demo) {
                        Text("SYNTHETIC SIGNAL DATA · DSCE, Bengaluru",
                            color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.labelLarge)
                        OutlinedButton(onClick = { setDemo(false) }) { Text("Switch to live GPS") }
                    }
                    if (!demo && tab in listOf(1, 3, 4)) {
                        Text(position?.let { "Live GPS · ±${number(currentFix?.accuracy?.toDouble() ?: 0.0, 0)} m · ${fixAge}s ago" }
                            ?: "Waiting for a current GPS fix")
                        if (!allowed) OutlinedButton(onClick = { askLocation() }) { Text("Allow location") }
                    }
                    when (tab) {
                        0 -> {
                            Section("Find connectivity when you need it most", "Device status and offline readiness.")
                            Panel("Device measurement") {
                                Text(if (locating) "Getting location…" else if (position != null)
                                    "${number(position.lat, 5)}, ${number(position.lon, 5)}"
                                    else if (allowed) "Waiting for a current GPS fix" else "GPS position unavailable")
                                if (currentFix?.hasAccuracy() == true) {
                                    Text("Accuracy ±${number(currentFix.accuracy.toDouble(), 0)} m (${if (fineLocation) "precise" else "approximate"}) · ${fixAge}s ago")
                                }
                                Text("${connection.transport} · ${connection.internetStatus}${if (connection.connected && !connection.unmetered) " · metered" else ""}")
                                if (airplaneMode) {
                                    Text("Airplane mode enabled · cellular radio is off")
                                } else {
                                    Text("${signal.operator ?: "Operator unavailable"} · ${signal.technology ?: "Technology unavailable"}")
                                    Text(signal.dbm?.let { "$it dBm reported by the serving cell · ${signal.ageSeconds}s ago" } ?: "Fresh serving-cell signal unavailable")
                                    signal.rsrp?.let { Text("Reference signal power (RSRP): $it dBm") }
                                    signal.rsrq?.let { Text("Reference signal quality (RSRQ): $it dB") }
                                }
                                Text("Cellular readings describe the radio link. Internet status describes the active connection, which may be Wi-Fi.")
                                OutlinedButton(onClick = {
                                    if (hasLocation(context)) scope.launch { refresh() } else askLocation()
                                }, enabled = !locating) { Text(if (allowed) "Refresh measurement" else "Allow location") }
                                if (preferences.contribute) {
                                    Button(enabled = currentFix != null && signal.dbm != null, onClick = {
                                        val sample = currentFix?.let { signal.observation(it) }
                                        if (sample == null) message = "Refresh first. Saving needs a recent accurate fix and usable radio data."
                                        else scope.launch {
                                            repo.save(sample)
                                            ScoutWork.schedule(context)
                                            message = "Sample saved to the upload queue"
                                        }
                                    }) { Text("Save sample") }
                                }
                            }
                            Panel("Offline readiness") {
                                Text(if (preferences.standby) "Smart Standby is on" else "Smart Standby is off")
                                Text(readiness.summary)
                                if (region != null) {
                                    Text("${cellList.size} cached cells · ${region.observations.size} observations" +
                                        if (readiness.hasWalkingGraph) " · ${routingRegion?.nodes?.size ?: 0} path nodes (${readiness.graphComponents} components)" else "")
                                }
                                Text(if (tracking) "Journey Protection running" else "Journey Protection stopped")
                                Button(onClick = { tab = 3 }) { Text("Journey controls") }
                                OutlinedButton(onClick = { tab = 1 }) { Text("Open connectivity map") }
                                OutlinedButton(onClick = { tab = 4 }) { Text("Offline assistance") }
                            }
                        }
                        1 -> {
                            Section("Connectivity map", "Compare SignalScout readings with TRAI’s public network experience map.")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (showTraiMap) OutlinedButton(onClick = { showTraiMap = false }) { Text("SignalScout map") }
                                else Button(onClick = { showTraiMap = false }) { Text("SignalScout map") }
                                if (showTraiMap) Button(onClick = { showTraiMap = true }) { Text("TRAI network map") }
                                else OutlinedButton(onClick = { showTraiMap = true }) { Text("TRAI network map") }
                            }
                            if (showTraiMap) {
                                Text("TRAI’s interactive map uses published, aggregated network tests. Choose the operator and coverage metric there; colors indicate reported experience, not a live reading from this phone.")
                                TraiCoverageMap(Modifier.fillMaxWidth().height(540.dp))
                                OutlinedButton(onClick = {
                                    openGoogle(android.net.Uri.parse("https://www.trai.gov.in/consumer-info/mobile-coverage-map/service-providers"))
                                }) { Text("Official operator coverage maps") }
                            } else {
                                OperatorFilter(operators, operator) { operator = it }
                                Toggle("Follow position", "Keep the map centered as your position updates.", follow) { follow = it }
                                ScoutMap(Modifier.fillMaxWidth().height(370.dp), routingRegion ?: region, filtered, samples, origin, path,
                                    currentFix?.accuracy?.takeUnless { demo }, target?.takeUnless { demo || path.isNotEmpty() }, follow)
                                NavigationReadout(origin, target, path, demo, routeResult.failureReason)
                                GoogleDirections(target)
                                if (demo && path.size > 1) OutlinedButton(onClick = {
                                    demoLat = path[1].lat
                                    demoLon = path[1].lon
                                }) { Text("Advance demo position") }
                                Text("Green: promising · Yellow: moderate · Red: weak · Grey: insufficient or stale")
                                if (operator == null && operators.size > 1) Text("All operators view shows the strongest historical score in each cell.")
                                Text(if (routingRegion != null) "Walking paths © OpenStreetMap contributors"
                                    else "Local connectivity overlay · offline street coverage unavailable")
                                Panel("Coverage data and sources") {
                                    Text("Map colors show SignalScout measurements saved in this area. Green means promising historical readings; grey means unknown or stale. TRAI’s public map is an online reference and is not cached for offline use.")
                                    OutlinedButton(onClick = {
                                        showTraiMap = true
                                    }) { Text("Show TRAI map here") }
                                }
                                if (filtered.isEmpty()) Text("Unknown signal coverage here. No cached readings for this region and operator.")
                                filtered.sortedByDescending { it.observed_at }.take(6).forEach { cell ->
                                    Text("${cell.operator} · ${cell.score?.let { "$it/100" } ?: "insufficient"} · ${cell.confidence} · ${cell.observed_at.take(10)}")
                                }
                            }
                        }
                        2 -> {
                            Section("Smart Preload", "Prepare the region while connected, then use the local cache.")
                            if (!demo) Panel("Prepare Google Maps") {
                                Text("For optional offline driving, download an area covering the full route in Google Maps.")
                                OutlinedButton(enabled = position != null, onClick = {
                                    position?.let {
                                        openGoogle(android.net.Uri.parse("https://www.google.com/maps/@").buildUpon()
                                            .appendQueryParameter("api", "1").appendQueryParameter("map_action", "map")
                                            .appendQueryParameter("center", "${it.lat},${it.lon}")
                                            .appendQueryParameter("zoom", "15").build())
                                    }
                                }) { Text("Open current area in Google Maps") }
                            }
                            Panel("Region package") {
                                val active = jobs.firstOrNull { it.state == WorkInfo.State.RUNNING }
                                    ?: jobs.firstOrNull { it.state == WorkInfo.State.ENQUEUED }
                                val completed = jobs.filter { it.state.isFinished && it.state != WorkInfo.State.CANCELLED }
                                    .maxByOrNull { it.outputData.getLong("finished", 0L) }
                                Text(when (active?.state) {
                                    WorkInfo.State.RUNNING -> active.progress.getString("stage") ?: "Downloading regional package"
                                    WorkInfo.State.ENQUEUED -> "Queued. Waiting for network policy or retry."
                                    else -> completed?.outputData?.getString("stage") ?: "Ready to download"
                                })
                                if (active?.state == WorkInfo.State.RUNNING) LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text(selected?.let { (row, data) ->
                                    "${number(data.center.lat, 4)}, ${number(data.center.lon, 4)} · refreshed ${iso(row.checkedAt)}"
                                } ?: "No cached package for this position")
                                Text("Telemetry: ${region?.observations?.size ?: 0} cached samples · ${if (readiness.isFresh) "fresh" else "stale (>7 days)"}")
                                Text(if (routingRegion != null) "Offline walking paths cached (${routingRegion.nodes.size} nodes, ${readiness.graphComponents} connected components)"
                                    else "No offline walking paths cached")
                                Text("${number(bytes / 1024.0, 1)} KB · ${cached.size} stored packages")
                                Button(enabled = origin != null && !simulatedOffline, onClick = {
                                    origin?.let { ScoutWork.preload(context, it, demo, manual = true) }
                                }) { Text(if (demo) "Download this region" else "Download nearby 1 km") }
                                if (!demo) Text("Downloads mapped public walking paths from OpenStreetMap and any available signal readings.")
                                if (origin == null) Text("Allow location from Home or select the synthetic demo.")
                                Toggle("Wi-Fi only", "Wait for an eligible Wi-Fi connection.", preferences.wifi) {
                                    update(preferences.copy(wifi = it))
                                }
                                Toggle("Automatic preload", "Prepare data in standby and during journeys.", preferences.auto) {
                                    update(preferences.copy(auto = it))
                                }
                            }
                            Panel("DSCE campus demo") {
                                OutlinedButton(onClick = {
                                    val url = android.net.Uri.parse("https://www.google.com/maps/search/?api=1&query=Dayananda+Sagar+College+of+Engineering+Kumaraswamy+Layout+Bengaluru")
                                    try { context.startActivity(Intent(Intent.ACTION_VIEW, url)) }
                                    catch (_: android.content.ActivityNotFoundException) { message = "No app can open Google Maps" }
                                }) { Text("Open DSCE in Google Maps") }
                                Toggle("Use synthetic demo", "Use the demo coordinates and synthetic observations.", demo) {
                                    setDemo(it)
                                }
                                if (demo) {
                                    OutlinedButton(onClick = {
                                        scope.launch {
                                            message = try {
                                                withContext(Dispatchers.IO) { repo.loadBundledDemo() }
                                                "Bundled demo is ready for offline use"
                                            } catch (_: java.io.IOException) { "Bundled demo could not be loaded" }
                                        }
                                    }) { Text("Load bundled demo") }
                                    Toggle("Simulate internet loss", "Use cached views without scheduling new downloads.", simulatedOffline) {
                                        simulatedOffline = it
                                    }
                                }
                            }
                        }
                        3 -> {
                            Section("Journey Protection", "Foreground tracking prepares regional data as you move.")
                            Panel("Journey status") {
                                Text(if (tracking) "Tracking active" else "Tracking stopped")
                                Text("Offline readiness: ${readiness.summary}")
                                Text(target?.let { "Destination: ${number(it.lat, 4)}, ${number(it.lon, 4)}" }
                                    ?: "Select a destination from Offline Assistance.")
                                NavigationReadout(origin, target, path, demo, routeResult.failureReason)
                                GoogleDirections(target)
                                if (!demo) DestinationEditor(target, ::selectTarget)
                                val weak = cellList.filter { it.score != null && it.score < 40 && ageDays(it.observed_at) <= 30 }
                                    .filter { cell -> origin?.distance(cell.point)?.let { it <= 3 } == true }
                                    .filter { cell -> path.isEmpty() || path.any { it.distance(cell.point) < 0.45 } }
                                Text("${weak.size} weak historical cells ${if (path.isEmpty()) "nearby" else "along demo route"}")
                                Button(onClick = { journey() }) { Text(if (tracking) "Stop journey" else "Start journey") }
                                OutlinedButton(onClick = { tab = 4 }) { Text("Choose from recommendations") }
                                if (path.isNotEmpty()) OutlinedButton(onClick = { tab = 1 }) { Text("View route on map") }
                                Text("Journey tracking uses device GPS. Demo route planning uses simulated coordinates.")
                            }
                        }
                        4 -> {
                            Section("Offline assistance", if (online) "Connected · recommendations still use locally cached data."
                                else "Internet unavailable · using locally cached data.")
                            Text(origin?.let { "Position: ${number(it.lat, 5)}, ${number(it.lon, 5)}" } ?: "GPS position unavailable")
                            Text("Historical scores rank past measurements. Only Home shows a current radio reading for your phone.")
                            OperatorFilter(operators, operator) { operator = it }
                            if (!demo) {
                                val carrier = operator ?: signal.operator
                                val nearest = remember(cellList, position, carrier) {
                                    if (position != null && carrier != null)
                                        nearestStrongSignal(cellList, position, carrier) else null
                                }
                                Panel("Nearest promising signal · 1 km") {
                                    when {
                                        position == null -> Text("Waiting for a current GPS fix.")
                                        carrier == null -> Text("Select your carrier to match cached readings.")
                                        nearest == null -> Text("No recent, strong cached readings for $carrier within 1 km.")
                                        else -> {
                                            Text("$carrier · ${number(nearest.distance * 1000, 0)} m straight line · historical score ${nearest.cell.score}/100")
                                            Button(onClick = {
                                                selectTarget(nearest.cell.point)
                                                tab = 1
                                            }) { Text("Show walking route") }
                                        }
                                    }
                                    if (!online) Text("Walking uses cached OpenStreetMap paths when the destination is reachable.")
                                }
                            }
                            Recommendations(advice, { routingRegion != null }) { candidate, showMap ->
                                selectTarget(candidate.cell.point)
                                tab = if (showMap) 1 else 3
                            }
                        }
                        else -> SettingsScreen(preferences, allowed, { askLocation() }, { update(it) },
                            { work.cancelAllWorkByTag(ScoutWork.TAG); scope.launch { repo.clearCache() } },
                            { scope.launch { repo.clearSamples() } }, bytes, pending) { raw ->
                            val url = raw.trim().toHttpUrlOrNull()
                            if (url == null || (url.scheme != "https" && url.host != "localhost") ||
                                url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) {
                                message = "Enter an HTTPS base URL or http://localhost:8000/ for USB development."
                            } else {
                                if (url.toString().trimEnd('/') + "/" != preferences.endpoint) {
                                    scope.launch { repo.clearCache() }
                                    update(preferences.copy(endpoint = url.toString().trimEnd('/') + "/"))
                                }
                                message = "Backend URL saved"
                            }
                        }
                    }
                }
            }
        }
    }
}
