from collections import defaultdict
from datetime import UTC, datetime
from math import asin, cos, floor, radians, sin, sqrt

CELL_SIZE = 0.005


def distance_km(lat, lon, other_lat, other_lon):
    a = sin(radians(other_lat - lat) / 2) ** 2
    a += cos(radians(lat)) * cos(radians(other_lat)) * sin(radians(other_lon - lon) / 2) ** 2
    return 12742 * asin(sqrt(min(1, a)))


def cells_for(observations, now=None):
    now = now or datetime.now(UTC)
    groups = defaultdict(list)
    for obs in observations:
        size = 0.0005 if obs["source"] == "synthetic" else CELL_SIZE
        x = floor(obs["longitude"] / size)
        y = floor(obs["latitude"] / size)
        groups[x, y, obs["operator"], obs["source"]].append(obs)

    cells = []
    for (x, y, operator, source), group in sorted(groups.items()):
        size = 0.0005 if source == "synthetic" else CELL_SIZE
        last = max(obs["observed_at"] for obs in group)
        samples = {}
        for obs in group:
            parsed_at = datetime.fromisoformat(obs["observed_at"])
            if parsed_at.tzinfo is None:
                parsed_at = parsed_at.replace(tzinfo=UTC)
            age = max(0, (now - parsed_at).total_seconds() / 86400)
            if obs["dbm"] is None or obs["accuracy_m"] > 100 or age > 30:
                continue
            weight = (1 - obs["accuracy_m"] / 125) / (1 + age / 7)
            lower, upper = (-120, -75) if obs["technology"] in {"LTE", "NR"} else (-110, -65)
            strength = max(0, min(100, 100 * (obs["dbm"] - lower) / (upper - lower)))
            # Cap closely repeated samples at one per UTC hour per cell.
            hour = obs["observed_at"][:13]
            if hour not in samples or weight > samples[hour][1]:
                samples[hour] = (strength, weight, obs)
        score = None
        if len(samples) >= 2:
            score = round(sum(s * w for s, w, _ in samples.values()) /
                          sum(w for _, w, _ in samples.values()) / 5) * 5
        confidence = "insufficient"
        if score is not None:
            confidence = "higher" if len(samples) >= 5 and sum(w for _, w, _ in samples.values()) >= 2.5 else "limited"
            last = max(obs["observed_at"] for _, _, obs in samples.values())
        signals = [obs["dbm"] for _, _, obs in samples.values()]
        cells.append(dict(
            id=f"{x}:{y}:{operator}:{source}", latitude=round((y + 0.5) * size, 6),
            longitude=round((x + 0.5) * size, 6), operator=operator, source=source,
            score=score, confidence=confidence, count=len(group), supporting_hours=len(samples),
            observed_at=last,
            kind="historical" if score is not None else "insufficient",
            mean_dbm=round(sum(signals) / len(signals)) if signals else None,
        ))
    return cells


def recommendations(cells, lat, lon, radius_km, now=None):
    now = now or datetime.now(UTC)
    ranked = []
    for cell in cells:
        if cell["score"] is None or cell["score"] < 45:
            continue
        age = max(0, (now - datetime.fromisoformat(cell["observed_at"])).total_seconds() / 86400)
        distance = distance_km(lat, lon, cell["latitude"], cell["longitude"])
        if age > 30 or distance > radius_km:
            continue
        merit = cell["score"] - 6 * distance - age + (8 if cell["confidence"] == "higher" else 0)
        ranked.append((merit, dict(cell, distance_km=round(distance, 2))))
    return [cell for _, cell in sorted(ranked, key=lambda entry: (-entry[0], entry[1]["id"]))[:20]]
