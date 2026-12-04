"""Build a bounded offline pedestrian graph from OpenStreetMap ways."""

from collections import deque
from concurrent.futures import ThreadPoolExecutor
from functools import lru_cache
from math import ceil, cos, radians
import random
import time
import xml.etree.ElementTree as ET

import httpx

from app.services.scoring import distance_km

WALKABLE = ("footway", "path", "pedestrian", "steps", "living_street", "residential",
            "service", "unclassified", "tertiary", "track")
RESTRICTED = {"no", "private", "customers", "permit", "agricultural", "forestry", "delivery"}
BLOCKING_BARRIERS = {"wall", "fence", "locked", "hedge", "ditch"}
GATED_BARRIERS = {"gate", "swing_gate", "lift_gate", "kissing_gate"}
MAX_NODES = 30_000
HEADERS = {"User-Agent": "SignalScout/offline-walking-prototype"}
RETRYABLE_STATUS = {429, 500, 502, 503, 504}


def _node_blocked(tags: dict[str, str]) -> bool:
    if tags.get("access") in RESTRICTED or tags.get("foot") in RESTRICTED:
        return True
    barrier = tags.get("barrier")
    if barrier in BLOCKING_BARRIERS:
        return True
    if barrier in GATED_BARRIERS and (
        tags.get("access") in RESTRICTED or tags.get("foot") in RESTRICTED
    ):
        return True
    return False


def _way_blocked(tags: dict[str, str]) -> bool:
    if tags.get("highway") not in WALKABLE:
        return True
    if tags.get("access") in RESTRICTED or tags.get("foot") in RESTRICTED:
        return True
    if tags.get("area") == "yes" or tags.get("indoor") == "yes":
        return True
    if "construction" in tags or tags.get("highway") in {"proposed", "construction"}:
        return True
    return False


def build_graph(elements, latitude, longitude, radius):
    points = {
        item["id"]: (item["lat"], item["lon"]) for item in elements
        if item["type"] == "node"
        and not _node_blocked(item.get("tags", {}))
        and distance_km(latitude, longitude, item["lat"], item["lon"]) <= radius
    }
    nodes, index, edges = [], {}, set()

    def node(key, point):
        if key not in index:
            if len(nodes) >= MAX_NODES:
                raise ValueError("Walking graph exceeds the package limit")
            index[key] = len(nodes)
            nodes.append(point)
        return index[key]

    for way in elements:
        tags = way.get("tags", {})
        if way.get("type") != "way" or _way_blocked(tags):
            continue
        for a, b in zip(way["nodes"], way["nodes"][1:]):
            if a == b or a not in points or b not in points:
                continue
            a, b = sorted((a, b))
            start, end = points[a], points[b]
            divisions = max(1, ceil(distance_km(*start, *end) / 0.02))
            left = node(a, start)
            for step in range(1, divisions + 1):
                point = tuple(round(x + (y - x) * step / divisions, 7)
                              for x, y in zip(start, end))
                right = node(b, end) if step == divisions else node((a, b, step), point)
                edges.add(tuple(sorted((left, right))))
                left = right
    return nodes, sorted(edges)


def graph_components(nodes, edges) -> tuple[int, int]:
    """Return (component_count, largest_component_size) for an undirected graph."""
    if not nodes:
        return 0, 0
    adj: list[list[int]] = [[] for _ in range(len(nodes))]
    for a, b in edges:
        if 0 <= a < len(nodes) and 0 <= b < len(nodes) and a != b:
            adj[a].append(b)
            adj[b].append(a)
    visited = [False] * len(nodes)
    components = 0
    largest = 0
    for start in range(len(nodes)):
        if visited[start]:
            continue
        components += 1
        size = 0
        queue = deque([start])
        visited[start] = True
        while queue:
            cur = queue.popleft()
            size += 1
            for nxt in adj[cur]:
                if not visited[nxt]:
                    visited[nxt] = True
                    queue.append(nxt)
        largest = max(largest, size)
    return components, largest


def _get_with_retry(url: str, params: dict, timeout: float, max_attempts: int = 3) -> httpx.Response:
    last_exc: Exception | None = None
    for attempt in range(max_attempts):
        try:
            result = httpx.get(url, params=params, headers=HEADERS, timeout=timeout)
            if result.status_code in RETRYABLE_STATUS and attempt + 1 < max_attempts:
                retry_after = result.headers.get("Retry-After")
                delay = float(retry_after) if retry_after and retry_after.isdigit() else (0.5 * (2 ** attempt))
                time.sleep(min(delay, 4.0) + random.uniform(0.0, 0.25))
                continue
            result.raise_for_status()
            return result
        except (httpx.TimeoutException, httpx.ConnectError, httpx.RemoteProtocolError) as exc:
            last_exc = exc
            if attempt + 1 < max_attempts:
                time.sleep(0.5 * (2 ** attempt) + random.uniform(0.0, 0.25))
                continue
            raise
    assert last_exc is not None
    raise last_exc


def osm_vectors(latitude, longitude, radius):
    delta = radius / 110
    width = delta / max(0.05, cos(radians(abs(latitude) + delta)))
    south, north = max(-89.999, latitude - delta), min(89.999, latitude + delta)
    west, east = longitude - width, longitude + width
    if south >= north or west < -180 or east > 180:
        raise ValueError("This area cannot be downloaded from the fallback provider")

    def fetch(box):
        result = _get_with_retry(
            "https://api.openstreetmap.org/api/0.6/map",
            params={"bbox": ",".join(f"{entry:.7f}" for entry in box)},
            timeout=20,
            max_attempts=2,
        )
        if len(result.content) > 32_000_000:
            raise ValueError("OpenStreetMap extract exceeds the download limit")
        root = ET.fromstring(result.content)
        items = {}
        for element in root:
            if element.tag not in {"node", "way"}:
                continue
            identity = int(element.attrib["id"])
            tags = {tag.attrib["k"]: tag.attrib["v"] for tag in element.findall("tag")}
            if element.tag == "node":
                item = {"lat": float(element.attrib["lat"]), "lon": float(element.attrib["lon"])}
            elif tags.get("highway") in WALKABLE:
                item = {"nodes": [int(child.attrib["ref"]) for child in element.findall("nd")]}
            else:
                continue
            items[element.tag, identity] = dict(item, type=element.tag, id=identity, tags=tags)
        return items

    boxes = [(a, c, b, d) for a, b in ((west, longitude), (longitude, east))
             for c, d in ((south, latitude), (latitude, north))]
    combined = {}
    with ThreadPoolExecutor(max_workers=4) as executor:
        for items in executor.map(fetch, boxes):
            combined.update(items)
    return combined.values()


@lru_cache(maxsize=12)
def _walking_graph_cached(latitude: float, longitude: float, radius: float, cache_epoch: int):
    modes = "|".join(WALKABLE)
    query = (f'[out:json][timeout:12];way["highway"~"^({modes})$"]'
             f'(around:{radius * 1000:.0f},{latitude:.6f},{longitude:.6f});(._;>;);out body qt;')
    try:
        result = _get_with_retry(
            "https://overpass-api.de/api/interpreter",
            params={"data": query},
            timeout=12,
            max_attempts=3,
        )
        payload = result.json()
        if payload.get("remark") or "elements" not in payload:
            raise ValueError("OpenStreetMap returned an incomplete extract")
        elements = payload["elements"]
    except (httpx.HTTPError, ValueError, KeyError):
        try:
            elements = osm_vectors(latitude, longitude, radius)
        except ET.ParseError as exc:
            raise ValueError("OpenStreetMap returned an invalid vector extract") from exc
    return build_graph(elements, latitude, longitude, radius)


def walking_graph(latitude, longitude, radius, cache_epoch):
    # Quantize to ~11 m grid so minor GPS jitter reuses the cached Overpass response.
    return _walking_graph_cached(round(latitude, 4), round(longitude, 4), round(radius, 3), cache_epoch)
