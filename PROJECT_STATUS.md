# SignalScout — Project Status

> **Prepare before connectivity disappears. Help users find their way back to a usable network.**

SignalScout is an offline-first Android connectivity intelligence prototype with a FastAPI geospatial backend.

---

## Architecture

```mermaid
flowchart LR
    Phone["Android App (Compose + Material 3)"]
    GPS["Fused Location + Telephony APIs"]
    Room["Room Cache (Regions + Pending Samples)"]
    WM["WorkManager + JourneyService"]
    Map["MapLibre Local Vector Overlay + Dijkstra Router"]
    API["FastAPI Backend"]
    DB["SQLite / PostgreSQL + PostGIS"]
    OSM["Overpass API / OSM Vector Fallback"]

    GPS --> Phone
    Phone --> Room
    WM --> Room
    Room --> Map
    WM <-->|"HTTPS / ADB Tunnel (ETag, Batch Sync)"| API
    API <--> DB
    API -->|"1 km Walking Graph"| OSM
```

---

## Implemented Features

### Android
- **Home Dashboard**: Live GPS coordinates, accuracy (precise vs approximate), fix age, active network transport and internet validation status (separate from cellular signal), serving-cell operator/technology/dBm/RSRP/RSRQ, airplane mode detection, manual sample contribution, and separate offline readiness summary.
- **Connectivity Map**: Local MapLibre vector overlay with color-coded historical cells, underlying sample dots, cached walking path geometry, route polyline, accuracy circle, operator filter, follow-position toggle, and synthetic demo stepping.
- **Smart Preload**: WorkManager-scheduled and manual 1 km region downloads (`~220 m` grid snapping for walking-map ETag reuse), separate telemetry/walking-graph/freshness/component-count readiness, Wi-Fi-only and automatic preload preferences, storage budget trimming, and bundled DSCE offline demo.
- **Journey Protection**: User-controlled foreground location service (`foregroundServiceType="location"`) with persistent notification, stop action, permission-revocation guard, destination-aware 2 km lookahead preload, and weak-cell warning count.
- **Offline Assistance**: Nearest strong same-carrier signal within 1 km, ranked recommendations within 5 km, explicit offline status banner, and offline walking route action with clear failure reasons when paths are disconnected or >60 m away.
- **Settings**: Location permission status, opt-in manual contribution toggle, pending sample queue count and deletion, Smart Standby, Automatic preload, Wi-Fi-only transfers, cache budget (5/10/25 MB), cache clearing, and validated backend URL configuration.

### Backend
- **FastAPI + SQLAlchemy**: SQLite default (`signalscout.db`) and PostgreSQL/PostGIS (`ST_DWithin`) support, composite indexes on `(latitude, longitude)` and `(operator, observed_at)`.
- **Ingestion & Queries**: Idempotent UUID observation ingestion (`POST /api/observations`, `POST /api/observations/batch`), spatial nearby and bounding-box queries, operator list, stats, and versioned regional package downloads with `ETag` / `If-None-Match` (HTTP 304).
- **Scoring Engine**: Transparent rule-based scoring by `0.005°` cell, operator, and source, capped at 1 sample per UTC hour, requiring ≥2 supporting hours within 30 days and ≤100 m accuracy.
- **1 km Walking Graph**: Overpass API downloader with bounded retries, exponential backoff + jitter, and OSM 0.6 vector fallback; filters restricted access (`no`, `private`, `customers`, `permit`, `agricultural`, `forestry`, `delivery`), `area=yes`, `indoor=yes`, `construction`, and blocking barriers; computes connected component metadata.

---

## Verification Status

### Automated Verification (Verified on `claude/signalscout-hardening`)
- **Backend (`pytest`)**: 7/7 tests passing (health, ingestion, batch/duplicates, validation, spatial queries, scoring, ETag 304, OSM area/indoor/barrier filtering, disconnected component detection, downloader failure 503).
- **Android Unit Tests (`testDebugUnitTest`)**: All unit tests passing (nearest strong signal, distance/bearing, recommendations, multi-candidate Dijkstra snapping, disconnected graph failure reasons, readiness evaluation).
- **Android Debug Build (`assembleDebug`)**: Compiles and packages `app-debug.apk` cleanly with JDK 17 and Android SDK 36.

### Physical Device Field Validation (Pending Owner Execution)
- The latest `claude/signalscout-hardening` build has **not** yet been installed on a physical Android phone.
- See [Demo & Phone Test Checklist](docs/demo.md) (Tests A–E) for step-by-step physical device verification:
  - Test A: APK installation, permissions, live GPS, serving-cell readings.
  - Test B: 1 km walking map download, path accuracy, snapping, disconnected paths.
  - Test C: Real observation collection, arrival quality comparison, radio vs internet check.
  - Test D: Full offline mode (Wi-Fi + mobile data off) and app restart while offline.
  - Test E: Reconnection batch synchronization and duplicate handling.
- PostgreSQL/PostGIS verification against a live PostgreSQL instance remains pending if an instance is configured.

---

## Known Limitations

- **Prototype dataset**: Signal coverage is limited to collected observations and the bundled synthetic DSCE campus demo (`SYNTHETIC DEMO DATA`).
- **Offline street display**: MapLibre renders cached connectivity cells, samples, and downloaded 1 km walking-graph edges on a local vector canvas; general offline basemap tiles are not bundled (OSM tile bulk download is prohibited by OSMF policy).
- **Walking route guidance**: SignalScout computes and displays a route polyline on cached OSM paths without turn-by-turn voice navigation. OSM tags do not guarantee real-world public access.
- **Android background limits**: Continuous background tracking outside an active foreground Journey Protection service is restricted by Android OS; Smart Standby runs only while the app is visible, and WorkManager handles deferred transfers subject to OS battery/network constraints.
- **Speed tests**: Schema supports `download_mbps` and `upload_mbps`, but the Android client does not execute automated speed tests.

---

## Attribution & Licensing

- **OpenStreetMap**: Walking path extracts are © OpenStreetMap contributors, licensed under the [Open Database License (ODbL)](https://www.openstreetmap.org/copyright).
