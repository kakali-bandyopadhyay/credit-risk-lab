"""Fetch the six disjoint ICE BofA OAS rating series from FRED."""

from __future__ import annotations

import argparse
import csv
import json
import os
from datetime import date
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import urlopen

SERIES = {
    "BAMLC0A2CAA": "AA",
    "BAMLC0A3CA": "A",
    "BAMLC0A4CBBB": "BBB",
    "BAMLH0A1HYBB": "BB",
    "BAMLH0A2HYB": "B",
    "BAMLH0A3HYC": "CCC",
}


def load_dotenv(path: Path) -> None:
    if not path.exists():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        os.environ.setdefault(key.strip(), value.strip().strip("\"'"))


def parse_observations(payload: dict) -> list[tuple[str, float]]:
    """Parse a FRED observations response and convert percentage points to bp."""
    rows = []
    for item in payload.get("observations", []):
        value = item.get("value", ".")
        if value == ".":
            continue
        observed = date.fromisoformat(item["date"])
        rows.append((observed.isoformat(), float(value) * 100.0))
    return sorted(rows)


def fetch_series(series_id: str, api_key: str) -> list[tuple[str, float]]:
    params = urlencode({"series_id": series_id, "api_key": api_key, "file_type": "json"})
    url = f"https://api.stlouisfed.org/fred/series/observations?{params}"
    with urlopen(url, timeout=30) as response:  # nosec - fixed public FRED endpoint
        payload = json.load(response)
    rows = parse_observations(payload)
    if not rows:
        raise RuntimeError(f"FRED returned no observations for {series_id}")
    return rows


def write_series(path: Path, rows: list[tuple[str, float]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as stream:
        writer = csv.writer(stream)
        writer.writerow(["date", "oas_bp"])
        writer.writerows((observed, f"{value:.6f}") for observed, value in rows)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output-dir", type=Path, default=Path("data/fred"))
    parser.add_argument("--env-file", type=Path, default=Path(".env"))
    args = parser.parse_args()
    load_dotenv(args.env_file)
    key = os.environ.get("FRED_API_KEY", "").strip()
    if not key:
        raise SystemExit("FRED_API_KEY is required (set it in .env or the environment)")

    # Stop on the first FRED error. Do not substitute another series for a failed ID.
    for series_id in SERIES:
        rows = fetch_series(series_id, key)
        write_series(args.output_dir / f"{series_id}.csv", rows)
        print(f"{series_id}: {rows[0][0]} through {rows[-1][0]} ({len(rows)} observations)")


if __name__ == "__main__":
    main()
