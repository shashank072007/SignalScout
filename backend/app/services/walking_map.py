"""Build a bounded offline pedestrian graph from OpenStreetMap ways."""

from functools import lru_cache
from concurrent.futures import ThreadPoolExecutor
from math import ceil, cos, radians
import xml.etree.ElementTree as ET

import httpx

from app.services.scoring import distance_km

WALKABLE = ("footway", "path", "pedestrian", "steps", "living_street", "residential",
            "service", "unclassified", "tertiary", "track")
RESTRICTED = {"no", "private", "customers", "permit"}
MAX_NODES = 30_000
HEADERS = {"User-Agent": "SignalScout/offline-walking-prototype"}


def build_graph(elements, latitude, longitude, radius):
    points = {
        item["id"]: (item["lat"], item["lon"]) for item in elements
        if item["type"] == "node"
        and item.get("tags", {}).get("access") not in RESTRICTED
        and item.get("tags", {}).get("foot") not in RESTRICTED
        and item.get("tags", {}).get("barrier") not in {"wall", "fence", "locked"}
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
        if (way["type"] != "way" or tags.get("highway") not in WALKABLE
                or tags.get("access") in RESTRICTED or tags.get("foot") in RESTRICTED
                or "construction" in tags):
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


def osm_vectors(latitude, longitude, radius):
    delta = radius / 110
    width = delta / max(0.05, cos(radians(abs(latitude) + delta)))
    south, north = latitude - delta, latitude + delta
    west, east = longitude - width, longitude + width
    if south < -90 or north > 90 or west < -180 or east > 180:
        raise ValueError("This area cannot be downloaded from the fallback provider")

    def fetch(box):
        result = httpx.get("https://api.openstreetmap.org/api/0.6/map",
                           params={"bbox": ",".join(f"{entry:.7f}" for entry in box)},
                           headers=HEADERS, timeout=20)
        result.raise_for_status()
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
def walking_graph(latitude, longitude, radius, cache_epoch):
    modes = "|".join(WALKABLE)
    query = (f'[out:json][timeout:12];way["highway"~"^({modes})$"]'
             f'(around:{radius * 1000:.0f},{latitude:.6f},{longitude:.6f});(._;>;);out body qt;')
    try:
        result = httpx.get("https://overpass-api.de/api/interpreter", params={"data": query},
                           timeout=10, headers=HEADERS)
        result.raise_for_status()
        payload = result.json()
        if payload.get("remark"):
            raise ValueError("OpenStreetMap returned an incomplete extract")
        elements = payload["elements"]
    except (httpx.HTTPError, ValueError, KeyError):
        try:
            elements = osm_vectors(latitude, longitude, radius)
        except ET.ParseError as exc:
            raise ValueError("OpenStreetMap returned an invalid vector extract") from exc
    return build_graph(elements, latitude, longitude, radius)
