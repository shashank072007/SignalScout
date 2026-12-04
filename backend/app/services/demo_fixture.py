"""Regenerate the bundled offline simulation from the canonical demo dataset."""

import json
from datetime import UTC, datetime
from pathlib import Path

from app.services.demo import CENTER, EDGES, NODES, demo_observations
from app.services.scoring import cells_for


def write_fixture():
    day = datetime(2000, 1, 2, tzinfo=UTC)
    observations = demo_observations(day)
    package = dict(schema_version=1, synthetic=True, latitude=CENTER[0], longitude=CENTER[1],
                   radius_km=5.0, cells=cells_for(observations, day), observations=observations,
                   nodes=NODES, edges=EDGES)
    root = Path(__file__).resolve().parents[3]
    destination = root / "android/app/src/main/assets/demo-region.json"
    destination.parent.mkdir(parents=True, exist_ok=True)
    destination.write_text(json.dumps(package, separators=(",", ":")) + "\n", encoding="utf-8")


if __name__ == "__main__":
    write_fixture()
