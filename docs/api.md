# SignalScout API

The development backend serves OpenAPI at `/openapi.json` and interactive docs at `/docs`.

| Method and path | Inputs and behavior |
|---|---|
| GET /health | Process health. |
| POST /api/observations | One JSON sample. Returns inserted and duplicate counts. |
| POST /api/observations/batch | An array of 1–100 samples with idempotent UUIDs. |
| GET /api/connectivity/nearby | `latitude`, `longitude`, optional `radius_km` (up to 25), `operator`, and `demo`. Returns observations, historical cells and ranked recommendations. |
| GET /api/connectivity/region | `south`, `west`, `north`, `east`, optional `operator` and `demo`. Bounds may span up to two degrees. |
| GET /api/regions/download | Same location and radius as nearby, plus optional `demo` and `walking_map` (`walking_map=true` requires `demo=false` and `radius_km <= 1`). Returns a versioned package with `nodes`, `edges`, `graph_components`, and `largest_component_nodes`. Supports `If-None-Match` and HTTP 304. |
| GET /api/operators | Optional `demo` selects synthetic operators. |
| GET /api/stats | Measured counts and a separate demo observation count. |

Samples include UUID, latitude, longitude, operator, technology, accuracy in metres, and a timezone-aware observation timestamp. Optional fields include signal in dBm and upload or download Mbps. The server classifies accepted submissions as device observations and keeps demo data separate. Requested timestamps are normalized to UTC. Unsupported data returns HTTP 422. HTTP 413 indicates a region with too many observations. Narrow the query or select an operator.
