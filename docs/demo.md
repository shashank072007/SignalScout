# Hackathon walkthrough

## Connect an Android phone

1. On the phone, find **Build number** under **Settings → About phone** and tap it seven times. On some phones it is under **Software information**.
2. Open **Developer options** in Settings and enable **USB debugging**. Unlock the phone, connect it to Windows using a USB data cable, and tap **Allow** on the debugging prompt.
3. Run `adb devices -l` using the full Platform-Tools path in the README. A phone marked `device` is ready. If it says `unauthorized`, check the prompt on the unlocked phone. If nothing is listed, try a data-capable cable, another USB port, or the phone's **File transfer** USB mode.

## Live GPS on the connected phone

1. Turn on Android Location and open SignalScout. If the app shows **SYNTHETIC DEMO DATA**, tap **Switch to live GPS**.
2. On **Home**, tap **Allow location** if needed. Select **Precise → While using the app**. Check the coordinates, accuracy, fix age, active transport and internet validation. Move outdoors farther than the accuracy radius for a visible position change.
3. Open **Map** and leave **Follow position** on. The blue marker follows current fixes and its circle shows estimated accuracy. Turn follow off to pan freely. **Journey → Start journey** keeps tracking through the foreground service when you leave the screen. Stop it when finished.
4. In **Journey**, enter destination latitude and longitude and tap **Set destination**, or choose a cached recommendation in **Offline**. The live map shows a dashed straight-line guide, and Map and Journey show distance and compass bearing. Real road directions require a road graph.
   After selecting a real destination, tap **Walk with Google Maps** for online pedestrian directions or **Drive with Google Maps** for driving. Google Maps can navigate offline by car when its downloaded area covers the full route. Google Maps walking directions require internet. The DSCE demo can still be walked through in SignalScout using the bundled campus graph. [Google Maps offline help](https://support.google.com/maps/answer/6291838/)
5. Keep the USB backend tunnel connected, switch to live GPS, and tap **Preload → Download nearby 1 km**. SignalScout requests public walking paths from OpenStreetMap within 1 km of the current fix and caches them alongside available signal readings. A USB download on mobile data requires turning off the app's **Wi-Fi only** setting.
6. In **Offline → Nearest promising signal**, select **Show walking route** if recent same-carrier observations support a candidate. SignalScout uses the cached paths if the endpoints are connected. You can also enter a destination inside the downloaded area under **Journey**. The map can be useful without any signal observations, but recommendations require measured data. Google Maps remains available separately for online walking and compatible offline driving.

## Synthetic offline demo

1. Start the backend and the app using the README. Attach a supported Android phone for real radio measurements. Enable location and refresh Home. Check the GPS display, reported operator or radio fields, and the independent internet status.
2. Open **Preload**, turn on **Use synthetic demo**, and tap **Download this region**. Leave Wi-Fi connected and wait for the telemetry count, refresh date, and offline routing status. If the phone is using mobile data with the USB backend tunnel, turn off the app's **Wi-Fi only** setting before retrying. **Load bundled demo** also seeds the same small simulation without a backend.
3. Open **Map**. Pan through the cells and sample dots, try **Demo Mobile** and **Demo Wireless**, and read the historical scores and confidence. The campus paths are from OpenStreetMap. Signal readings and the moving demo position are simulated.
4. Disable Wi-Fi and mobile data on the device. For a controlled simulation, use **Simulate internet loss** under Preload. The banner should read **OFFLINE MODE**. For testing synchronization use actual network controls, since the simulation changes the app display while WorkManager still follows the real network.
5. Open **Offline** and check distance, last observed date, dBm and confidence. Choose **View offline route** on an eligible demo cell. The line is calculated from the downloaded local graph. It is a demonstration route and should never be followed on actual roads.
   On **Map**, tap **Advance demo position** to move the simulated marker along the route and see the remaining distance change. Walking with the phone moves your live GPS marker in live mode.
6. To test real contribution, switch off demo mode, opt into manual samples in Settings, and use **Save sample** on Home. A sample requires a fresh, sufficiently accurate fix and serving-cell signal. With the device disconnected, verify the pending count in Settings. Reconnect and check that the queue drains and `GET /api/stats` increases. The emulator may not expose a usable serving cell.
7. With a supported device and location services enabled, use **Journey → Start journey**. Grant notifications if prompted, verify the notification, and check that movement leads to a queued preload. Stop from the Journey screen or notification.

## Additional device checks

| Scenario | Expected behavior |
|---|---|
| Location permission denied | Home explains that GPS is unavailable. Demo remains usable. |
| Location enabled but no fix | Home reports unavailable after the location attempt. Real preload requires a point. |
| Backend unreachable | Downloads show waiting, retry or an error. Cached packages remain readable. |
| Fresh install or cache cleared | Map and Offline handle empty data. Download or load a demo package to continue. |
| Switch operator | Map and recommendations filter the locally stored observations. |
| Change backend URL | Previously cached packages and pending samples are cleared to keep different server datasets separate. |
| App reopened after download | Offline package and route graph remain available in Room. |

## Physical Device Field Test Checklist

Run these tests on a physical Android phone after installing `app-debug.apk`:

- **TEST A — Installation**: Install the latest APK, grant Precise Location and Notification permissions, verify live GPS coordinates/accuracy on **Home**, and verify serving-cell operator, technology, and dBm (separate from internet status).
- **TEST B — Walking Map**: With the backend connected, tap **Preload → Download nearby 1 km**. Walk along mapped paths, verify route polyline and distance in **Map** and **Offline**, test snapping within 60 m, and verify clear failure messaging when endpoints are >60 m away or disconnected.
- **TEST C — Connectivity**: Opt into manual sample contribution in **Settings**, save real observations at multiple locations, verify timestamps and operator filtering, and compare recommended locations with actual measurements upon arrival (checking internet usability separately from radio dBm).
- **TEST D — Offline**: Preload the area, then disable Wi-Fi and mobile data. Verify **OFFLINE MODE** banner, live GPS, cached map overlay, cached observations, nearby recommendations, and offline route calculation. Force-close and restart the app while offline and verify all cached data persists.
- **TEST E — Reconnection**: Re-enable internet, verify queued observations drain via batch sync in **Settings** (`0 pending samples`), check `GET /api/stats` increases, and verify duplicate UUIDs are ignored.

## Verification record

- The debug APK built successfully. The Android unit tests cover ranked recommendations and routing on the local graph.
- On a physical phone, Home displayed a live GPS fix and a serving-cell dBm reading. Journey Protection entered foreground service state and was stopped after the check.
- The phone downloaded the synthetic package from FastAPI over USB. Cached recommendations and a MapLibre route remained usable with the USB backend tunnel removed. The OFFLINE MODE banner was exercised using the demo switch.
- Backend tests cover health, ingestion, duplicates, validation, spatial queries, scoring and package caching. The live backend passed the health and ETag checks with SQLite.
- Physical network loss and queued sample upload after reconnection still need a device test with contribution enabled. PostgreSQL/PostGIS also needs verification against an installed instance.

## DSCE campus map sources

SignalScout bundles a small OpenStreetMap extract around the Kumaraswamy Layout campus (12.9065–12.9110° N, 77.5645–77.5695° E). The extracted graph is in backend/app/services/dsce_graph.json. Campus paths © OpenStreetMap contributors, licensed under ODbL. [Attribution and license](https://www.openstreetmap.org/copyright). Check posted campus access and path conditions on the ground.

**Preload → DSCE campus demo → Open DSCE in Google Maps** opens the campus in Google Maps. Use Google Maps’ own Offline maps screen for its separate download. **Load bundled demo** in SignalScout loads the locally stored campus paths and synthetic signal data without a backend.
