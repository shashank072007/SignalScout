# Development notes

## PostgreSQL and PostGIS

1. Use the [official Windows download page](https://www.postgresql.org/download/windows/) to get the EDB installer. Select a supported PostgreSQL release with a matching PostGIS package in Stack Builder. The installer typically registers a Windows service and needs administrator approval.
2. Use Stack Builder to install PostGIS for the selected PostgreSQL instance. Provision a development database and application role. As an authorized database administrator, connect to that database and run `CREATE EXTENSION IF NOT EXISTS postgis;`.
3. Copy `backend/.env.example` to `backend/.env`. Uncomment `DATABASE_URL` and replace the placeholders with the development connection details. URL-encode reserved characters in credentials. From `backend`, run `.\.venv\Scripts\python.exe -m app.database.session` to check SQL connectivity and the extension.

SQLAlchemy creates the observations table on startup. The prototype stores indexed latitude, longitude and UTC timestamps in both backends. PostgreSQL nearby queries additionally apply PostGIS `ST_DWithin` through GeoAlchemy2. Enabling PostgreSQL does not transfer existing SQLite data. A later migration can add a geography column and GiST index.

## Android location and offline development

- Compose reads cached regional packages and pending sample counts from Room flows. A MainActivity location refresh uses Fused Location Provider. Available operator and registered-cell dBm are read from Android Telephony. Android 11+ uses the active data subscription when available. Approximate location, missing Google Play Services, emulator/SIM limitations and OEM telephony restrictions can reduce available readings.
- Live Home, Map, Journey and Offline screens request high-accuracy fixes about every three seconds while visible. Smart Standby uses balanced-power updates on other live screens. Journey Protection keeps the high-accuracy request active through its foreground service. Regional downloads use a coarse grid or a geometric lookahead of up to 2 km toward the destination. Android controls the actual fix cadence and precision.
- WorkManager handles scheduled transfers, current network constraints and bounded retries. Wi-Fi-only requires a Wi-Fi transport and an unmetered network. Region keys snap to a grid (~220 m for 1 km walking maps, ~2.8 km for regional telemetry), automatic refresh uses a 24-hour freshness window, and manual refresh sends the package ETag. Room replaces a package after complete validation. The storage budget applies to stored package bytes.
- Android background execution restrictions: Android limits background location access and periodic background execution. Smart Standby only polls balanced-power location while the app is visible. Continuous tracking requires the user-started `JourneyService` foreground service (`foregroundServiceType="location"`) with a persistent notification. WorkManager handles deferred uploads and preloads when network constraints are met.
- MapLibre renders a fully local style with connectivity cells, sample markers, GPS position and any packaged road geometry. The DSCE campus graph uses OpenStreetMap paths. Demo signal readings are synthetic. Dijkstra computes a route across that graph when both endpoints are close to it. General offline street maps and real-world routing require a separately licensed dataset. The OSM standard tile service prohibits bulk offline downloading. [OSMF tile usage policy](https://operations.osmfoundation.org/policies/tiles/)
- The user opts into contribution and explicitly saves each sample. The queue uses UUIDs for idempotent uploads. Journeys do not write a position history. The configurable backend is intended for a trusted hackathon deployment. Put internet-facing instances behind TLS, authentication and request limits.

## Scoring and roadmap

The backend groups observations by roughly 0.005° cell, operator and source. Scores need at least two supporting UTC hours, using accuracy, age and technology-specific signal bounds. Confidence rises with the number and weight of supporting hours. The app ranks nearby eligible cells by historical score, distance, freshness and confidence. Empty areas remain unscored. Speed has schema support, and the Android app does not run speed tests.

Future work includes an attributed offline street dataset, real road routing with route-aware preload, background standby opt-in where allowed, spatial migrations, abuse protections, collection consent for public deployments, and validation using diverse real devices and locations.
