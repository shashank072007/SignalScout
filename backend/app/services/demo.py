from datetime import UTC, datetime, timedelta
import json
from pathlib import Path
from uuid import NAMESPACE_URL, uuid5

GRAPH = json.loads(Path(__file__).with_name("dsce_graph.json").read_text(encoding="utf-8"))
NODES = GRAPH["nodes"]
EDGES = GRAPH["edges"]
CENTER = tuple(NODES[0])


def demo_observations(day=None):
    day = day or datetime.now(UTC).replace(hour=0, minute=0, second=0, microsecond=0)
    observations = []
    for i, node in enumerate(GRAPH["samples"]):
        lat, lon = NODES[node]
        for carrier, offset in (("Demo Mobile", 0), ("Demo Wireless", -8)):
            for sample in range(5 if i != 6 else 1):
                observations.append(dict(
                    id=str(uuid5(NAMESPACE_URL, f"signalscout/dsce/{i}/{carrier}/{sample}")),
                    latitude=lat, longitude=lon,
                    operator=carrier, technology="LTE", dbm=[-114, -106, -91, -82, -98, -79, -85, -100][i] + offset + sample,
                    accuracy_m=12 + sample, observed_at=(day - timedelta(hours=3 * (sample + 1))).isoformat(),
                    source="synthetic",
                ))
    return observations
