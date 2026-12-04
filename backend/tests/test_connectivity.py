from datetime import UTC, datetime, timedelta
from unittest.mock import patch
from uuid import uuid4

from fastapi.testclient import TestClient
import httpx

from app.database.session import Settings
from app.main import create_app
from app.services.demo import CENTER, demo_observations
from app.services.scoring import cells_for, recommendations
from app.services.walking_map import build_graph, graph_components, walking_graph


def test_ingestion_and_queries(tmp_path):
    app = create_app(Settings(database_url=f"sqlite:///{tmp_path / 'test.db'}"))
    lat, lon = CENTER
    query = dict(latitude=lat, longitude=lon, radius_km=5)
    now = datetime.now(UTC)
    first = dict(id=str(uuid4()), latitude=lat, longitude=lon, operator="Test Carrier",
                 technology="LTE", dbm=-85, accuracy_m=15, observed_at=now.isoformat())
    second = dict(first, id=str(uuid4()), observed_at=(now - timedelta(hours=2)).isoformat())
    with TestClient(app) as client:
        assert client.get("/api/connectivity/nearby", params=query).json()["cells"] == []
        assert client.post("/api/observations", json=first).json() == {"inserted": 1, "duplicates": 0}
        assert client.post("/api/observations/batch", json=[first, second, second]).json() == {
            "inserted": 1, "duplicates": 2
        }
        assert client.post("/api/observations", json=dict(first, latitude=91)).status_code == 422
        assert client.post("/api/observations", json=dict(first, source="synthetic")).status_code == 422
        assert client.post("/api/observations", json=dict(first, observed_at="2020-01-01T00:00:00Z")).status_code == 422
        assert client.get("/api/operators").json() == ["Test Carrier"]
        assert client.get("/api/stats").json()["observations"] == 2
        result = client.get("/api/connectivity/nearby", params=query).json()
        assert result["cells"][0]["score"] >= 70
        assert result["recommendations"][0]["count"] == 2
        assert not client.get("/api/connectivity/nearby", params=dict(query, operator="Other")).json()["cells"]
        assert client.get("/api/connectivity/region",
                          params=dict(south=12.9, west=77.5, north=13, east=77.7)).json()["cells"] == result["cells"]
        demo_query = dict(query, demo=True)
        package = client.get("/api/regions/download", params=demo_query)
        assert package.json()["synthetic"]
        assert package.json()["nodes"] and package.json()["edges"]
        assert all(obs["source"] == "synthetic" for obs in package.json()["observations"])
        cached = client.get("/api/regions/download", params=demo_query,
                            headers={"If-None-Match": package.headers["etag"]})
        assert cached.status_code == 304 and cached.content == b""


def test_scoring_excludes_old_and_inaccurate_support():
    now = datetime.now(UTC)
    rows = demo_observations()
    cells = cells_for(rows, now)
    assert any(cell["score"] is None for cell in cells)
    assert all(cell["source"] == "synthetic" for cell in cells)
    promising = recommendations(cells, *CENTER, 5, now)
    assert promising and promising[0]["score"] >= 45
    assert not recommendations(cells, *CENTER, 5, now + timedelta(days=31))
    assert all(cell["score"] is None for cell in cells_for(
        [dict(row, accuracy_m=150) for row in rows], now))


def test_walking_graph_respects_radius_access_and_shared_osm_nodes():
    elements = [
        {"type": "node", "id": 1, "lat": 0, "lon": 0},
        {"type": "node", "id": 2, "lat": 0, "lon": 0.001},
        {"type": "node", "id": 3, "lat": 0, "lon": 0.002},
        {"type": "node", "id": 4, "lat": 0, "lon": 0.04},
        {"type": "way", "nodes": [1, 2, 4], "tags": {"highway": "footway"}},
        {"type": "way", "nodes": [2, 3], "tags": {"highway": "footway", "access": "private"}},
    ]
    nodes, edges = build_graph(elements, 0, 0, 2)
    assert len(edges) > 1
    assert (0, 0.001) in nodes
    assert (0, 0.002) not in nodes
    assert (0, 0.04) not in nodes


def test_walking_graph_filters_areas_indoor_and_barriers():
    elements = [
        {"type": "node", "id": 1, "lat": 0.0, "lon": 0.0},
        {"type": "node", "id": 2, "lat": 0.0, "lon": 0.0005},
        {"type": "node", "id": 3, "lat": 0.0, "lon": 0.001, "tags": {"barrier": "wall"}},
        {"type": "node", "id": 4, "lat": 0.0, "lon": 0.0015, "tags": {"barrier": "gate", "access": "private"}},
        {"type": "node", "id": 5, "lat": 0.0005, "lon": 0.0},
        {"type": "node", "id": 6, "lat": 0.0005, "lon": 0.0005},
        {"type": "way", "nodes": [1, 2], "tags": {"highway": "footway"}},
        {"type": "way", "nodes": [2, 3], "tags": {"highway": "footway"}},
        {"type": "way", "nodes": [2, 4], "tags": {"highway": "footway"}},
        {"type": "way", "nodes": [1, 5, 6, 1], "tags": {"highway": "pedestrian", "area": "yes"}},
        {"type": "way", "nodes": [5, 6], "tags": {"highway": "corridor", "indoor": "yes"}},
    ]
    nodes, edges = build_graph(elements, 0.0, 0.0, 1.0)
    assert (0.0, 0.0005) in nodes
    assert (0.0, 0.001) not in nodes
    assert (0.0, 0.0015) not in nodes
    assert (0.0005, 0.0) not in nodes
    components, largest = graph_components(nodes, edges)
    assert components == 1
    assert largest == len(nodes)


def test_graph_components_detects_disconnected_islands():
    nodes = [(0.0, 0.0), (0.0, 0.001), (0.01, 0.01), (0.01, 0.011)]
    edges = [(0, 1), (2, 3)]
    components, largest = graph_components(nodes, edges)
    assert components == 2
    assert largest == 2


def test_download_validation_and_downloader_failure(tmp_path):
    app = create_app(Settings(database_url=f"sqlite:///{tmp_path / 'test.db'}"))
    lat, lon = CENTER
    with TestClient(app) as client:
        assert client.get("/api/regions/download", params=dict(latitude=lat, longitude=lon, radius_km=2, walking_map=True)).status_code == 422
        assert client.get("/api/connectivity/region", params=dict(south=13, west=77, north=12, east=78)).status_code == 422
        assert client.post("/api/observations/batch", json=[]).status_code == 422
        with patch("app.services.walking_map.httpx.get", side_effect=httpx.ConnectTimeout("timeout")), \
             patch("app.services.walking_map.time.sleep"):
            resp = client.get("/api/regions/download", params=dict(latitude=lat + 0.1, longitude=lon + 0.1, radius_km=1, walking_map=True))
            assert resp.status_code == 503
