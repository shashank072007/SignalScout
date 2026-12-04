import hashlib
import json
import time
import httpx
from datetime import UTC, datetime, timedelta
from math import cos, radians
from typing import Annotated

from fastapi import APIRouter, Body, HTTPException, Query, Request, Response
from geoalchemy2 import Geography
from sqlalchemy import and_, cast, func, or_, select
from sqlalchemy.dialects.postgresql import insert as postgres_insert
from sqlalchemy.dialects.sqlite import insert as sqlite_insert
from sqlalchemy.orm import Session

from app.database.models import Observation
from app.schemas.observation import ObservationIn
from app.services.demo import CENTER, EDGES, NODES, demo_observations
from app.services.scoring import cells_for, distance_km, recommendations
from app.services.walking_map import graph_components, walking_graph

router = APIRouter(prefix="/api")
Lat = Annotated[float, Query(ge=-90, le=90)]
Lon = Annotated[float, Query(ge=-180, le=180)]
Radius = Annotated[float, Query(gt=0, le=25)]
Operator = Annotated[str | None, Query(max_length=80)]
FIELDS = ("id", "latitude", "longitude", "operator", "technology", "dbm",
          "accuracy_m", "observed_at", "source")


def save(request, observations):
    rows = [dict(obs.model_dump(mode="json"), id=str(obs.id),
                 observed_at=obs.observed_at.isoformat(), source="device") for obs in observations]
    engine = request.app.state.engine
    insert = postgres_insert if engine.dialect.name == "postgresql" else sqlite_insert
    # One row per input avoids SQLite's parameter limit on older installations.
    with engine.begin() as connection:
        count = sum(connection.execute(
            insert(Observation).values(row).on_conflict_do_nothing(index_elements=["id"])
        ).rowcount for row in rows)
    return dict(inserted=count, duplicates=len(rows) - count)


@router.post("/observations")
def submit(observation: ObservationIn, request: Request):
    return save(request, [observation])


@router.post("/observations/batch")
def submit_batch(observations: Annotated[list[ObservationIn], Body(min_length=1, max_length=100)],
                 request: Request):
    return save(request, observations)


def fetch(request, south, west, north, east, operator, demo, circle=None):
    lon_filter = (or_(Observation.longitude >= west, Observation.longitude <= east)
                  if west > east else Observation.longitude.between(west, east))
    if demo:
        return [obs for obs in demo_observations() if south <= obs["latitude"] <= north
                and (west <= obs["longitude"] <= east if west <= east
                     else obs["longitude"] >= west or obs["longitude"] <= east)
                and (operator is None or obs["operator"] == operator)]
    condition = and_(Observation.latitude.between(south, north), lon_filter,
                     Observation.observed_at >= (datetime.now(UTC) - timedelta(days=90)).isoformat())
    if operator is not None:
        condition = and_(condition, Observation.operator == operator)
    engine = request.app.state.engine
    if circle is not None and engine.dialect.name == "postgresql":
        lat, lon, radius = circle
        geography = Geography(geometry_type="POINT", srid=4326)
        point = cast(func.ST_SetSRID(func.ST_MakePoint(Observation.longitude, Observation.latitude), 4326), geography)
        center = cast(func.ST_SetSRID(func.ST_MakePoint(lon, lat), 4326), geography)
        condition = and_(condition, func.ST_DWithin(point, center, radius * 1000, False))
    statement = select(Observation).where(condition).order_by(
        Observation.observed_at.desc(), Observation.id).limit(4001)
    with Session(engine) as session:
        rows = session.scalars(statement).all()
        if len(rows) > 4000:
            raise HTTPException(413, "Too many observations. Select a smaller region or an operator.")
        return [{key: getattr(row, key) for key in FIELDS} for row in rows]


def nearby_data(request, latitude, longitude, radius_km, operator, demo):
    delta = radius_km / 110
    south, north = max(-90, latitude - delta), min(90, latitude + delta)
    scale = cos(radians(max(abs(south), abs(north))))
    width = min(180, delta / max(scale, 0.000001))
    west, east = (-180, 180) if width == 180 else (
        (longitude - width + 180) % 360 - 180, (longitude + width + 180) % 360 - 180)
    rows = fetch(request, south, west, north, east, operator, demo,
                 circle=(latitude, longitude, radius_km))
    rows = [o for o in rows if distance_km(latitude, longitude, o["latitude"], o["longitude"]) <= radius_km]
    cells = cells_for(rows)
    return dict(observations=rows, cells=cells,
                recommendations=recommendations(cells, latitude, longitude, radius_km))


@router.get("/connectivity/nearby")
def nearby(request: Request, latitude: Lat, longitude: Lon, radius_km: Radius = 5,
           operator: Operator = None, demo: bool = False):
    return nearby_data(request, latitude, longitude, radius_km, operator, demo)


@router.get("/connectivity/region")
def region(request: Request, south: Lat, west: Lon, north: Lat, east: Lon,
           operator: Operator = None, demo: bool = False):
    if south >= north or north - south > 2 or not 0 < (east - west) % 360 <= 2:
        raise HTTPException(422, "Provide a bounding box with valid bounds up to two degrees wide and tall")
    rows = fetch(request, south, west, north, east, operator, demo)
    return dict(observations=rows, cells=cells_for(rows))


@router.get("/regions/download")
def download(request: Request, latitude: Lat, longitude: Lon,
             radius_km: Radius = 5, demo: bool = False, walking_map: bool = False):
    if walking_map and (demo or radius_km > 1):
        raise HTTPException(422, "Live walking maps are limited to a 1 km radius")
    data = nearby_data(request, latitude, longitude, radius_km, None, demo)
    has_campus_map = demo and distance_km(latitude, longitude, *CENTER) < radius_km
    nodes, edges = (NODES, EDGES) if has_campus_map else ([], [])
    if walking_map:
        try:
            nodes, edges = walking_graph(latitude, longitude, radius_km, int(time.time() // 3600))
        except (httpx.HTTPError, ValueError, KeyError) as exc:
            raise HTTPException(503, "Nearby walking paths could not be downloaded") from exc
    components, largest = graph_components(nodes, edges)
    data.update(schema_version=1, synthetic=demo, latitude=latitude, longitude=longitude,
                radius_km=radius_km, nodes=nodes, edges=edges,
                graph_components=components, largest_component_nodes=largest)
    body = json.dumps(data, separators=(",", ":"), allow_nan=False).encode()
    etag = '"' + hashlib.sha256(body).hexdigest() + '"'
    headers = {"ETag": etag, "Cache-Control": "private, no-cache"}
    if request.headers.get("if-none-match") == etag:
        return Response(status_code=304, headers=headers)
    return Response(body, media_type="application/json", headers=headers)


@router.get("/operators")
def operators(request: Request, demo: bool = False):
    if demo:
        return sorted({row["operator"] for row in demo_observations()})
    with Session(request.app.state.engine) as session:
        return list(session.scalars(select(Observation.operator).distinct().order_by(Observation.operator)))


@router.get("/stats")
def stats(request: Request):
    with Session(request.app.state.engine) as session:
        count, providers = session.execute(select(
            func.count(Observation.id), func.count(Observation.operator.distinct()))).one()
    return {"observations": count, "operators": providers, "synthetic_observations": len(demo_observations())}
