"""Generate the deterministic 125-name CDS book and a 100m CLO pool."""

from __future__ import annotations

import argparse
import csv
import json
from datetime import date
from pathlib import Path

import numpy as np

BUCKETS = (
    ("AA", "BAMLC0A2CAA", 10, ("AAA", "AA"), (0.60, 0.80, 1.00, 1.10, 1.20)),
    ("A", "BAMLC0A3CA", 25, ("A",), (0.60, 0.80, 1.00, 1.10, 1.20)),
    ("BBB", "BAMLC0A4CBBB", 40, ("BBB",), (0.60, 0.80, 1.00, 1.10, 1.20)),
    ("BB", "BAMLH0A1HYBB", 25, ("BB",), (0.85, 0.95, 1.00, 1.03, 1.05)),
    ("B", "BAMLH0A2HYB", 18, ("B",), (0.85, 0.95, 1.00, 1.03, 1.05)),
    ("CCC", "BAMLH0A3HYC", 7, ("CCC", "CC", "C"), (1.00, 1.00, 1.00, 1.00, 1.00)),
)
TENORS = (1, 3, 5, 7, 10)
SECTORS = ("Energy", "Materials", "Industrials", "Consumer", "Healthcare", "Technology", "Utilities", "Financials")
TOTAL_CLO_CENTS = 10_000_000_000  # 100 million currency units


def read_series(path: Path) -> dict[date, float]:
    values = {}
    with path.open(newline="", encoding="utf-8") as stream:
        for row in csv.DictReader(stream):
            key = date.fromisoformat(row["date"])
            value = row.get("oas_bp", row.get("value"))
            if value not in (None, "", "."):
                values[key] = float(value)
    if not values:
        raise ValueError(f"no OAS observations in {path}")
    return values


def pick_as_of(histories: dict[str, dict[date, float]], as_of: date | None) -> tuple[date, dict[str, float]]:
    if as_of is None:
        dates = set.intersection(*(set(v) for v in histories.values()))
        if not dates:
            raise ValueError("the six OAS files have no common observation date")
        as_of = max(dates)
    missing = [series for series, rows in histories.items() if as_of not in rows]
    if missing:
        raise ValueError(f"as-of {as_of} missing for series: {', '.join(missing)}")
    return as_of, {series: rows[as_of] for series, rows in histories.items()}


def write_csv(path: Path, columns: tuple[str, ...], rows: list[tuple[object, ...]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as stream:
        writer = csv.writer(stream)
        writer.writerow(columns)
        writer.writerows(rows)


def _date_after(year: int, month: int, day: int) -> date:
    return date(year, month, min(day, 28))


def generate(output_dir: Path, oas_csv_dir: Path, seed: int,
             as_of: date | None = None, loan_count: int = 200) -> dict[str, object]:
    rng = np.random.default_rng(seed)
    histories = {series: read_series(oas_csv_dir / f"{series}.csv") for _, series, *_ in BUCKETS}
    as_of, oas = pick_as_of(histories, as_of)
    issuer_rows, security_rows, quote_rows, position_rows, loan_rows, curve_rows = [], [], [], [], [], []
    total_names = sum(item[2] for item in BUCKETS)
    buyer_ids = set(rng.choice(np.arange(1, total_names + 1), size=round(total_names * 0.60), replace=False).tolist())
    name_no = 0
    for bucket, series_id, count, ratings, factors in BUCKETS:
        for _ in range(count):
            name_no += 1
            issuer_id, security_id = f"ISS-{name_no:03d}", f"SEC-{name_no:03d}"
            issuer_name, security_name = f"Issuer {name_no:03d}", f"Security {name_no:03d}"
            rating = str(rng.choice(ratings))
            sector = str(rng.choice(SECTORS))
            z = float(rng.normal())
            while z < -2.77 or z > 2.77:
                z = float(rng.normal())
            multiplier = float(np.exp(0.25 * z))
            five_year_bp = oas[series_id] * multiplier
            issuer_rows.append((issuer_id, issuer_name, "US"))
            security_rows.append((security_id, issuer_id, security_name, rating, sector, as_of.isoformat(), "infinity"))
            spreads = []
            for tenor, factor in zip(TENORS, factors, strict=True):
                spread = five_year_bp * factor
                spreads.append(spread)
                quote_rows.append((security_id, tenor, f"{spread:.6f}", as_of.isoformat()))
            side = "BUYER" if name_no in buyer_ids else "SELLER"
            notional = int(rng.integers(5, 26)) * 1_000_000
            coupon_bp = 100 if bucket in {"AA", "A", "BBB"} else 500
            position_rows.append((f"POS-{name_no:03d}", "SYNTHETIC-CDS", security_id, side,
                                  f"{notional:.4f}", f"{coupon_bp:.6f}", as_of.isoformat()))
            curve_rows.append({"security_id": security_id, "bucket": bucket, "series_id": series_id,
                               "oas_bp": oas[series_id], "multiplier": multiplier,
                               "spread_1y": spreads[0], "spread_3y": spreads[1],
                               "spread_5y": spreads[2], "spread_7y": spreads[3],
                               "spread_10y": spreads[4]})

    if loan_count < 1:
        raise ValueError("loan_count must be positive")
    weights = rng.integers(1, 100_000, size=loan_count, dtype=np.int64)
    cents = (weights * TOTAL_CLO_CENTS) // weights.sum()
    cents[-1] += TOTAL_CLO_CENTS - int(cents.sum())
    ratings = ("AAA", "AA", "A", "BBB", "BB", "B", "CCC")
    for i in range(loan_count):
        maturity_years = int(rng.integers(2, 8))
        loan_rows.append((f"LOAN-{i + 1:04d}", "SYNTHETIC-CLO-POOL", f"{cents[i] / 100:.2f}",
                          f"{rng.uniform(250, 900):.6f}", str(rng.choice(ratings)),
                          _date_after(as_of.year + maturity_years, as_of.month, as_of.day).isoformat()))

    output_dir.mkdir(parents=True, exist_ok=True)
    write_csv(output_dir / "issuer.csv", ("issuer_id", "name", "country_code"), issuer_rows)
    write_csv(output_dir / "security.csv", ("security_id", "issuer_id", "name", "rating", "sector", "valid_from", "valid_to"), security_rows)
    write_csv(output_dir / "cds_quote.csv", ("security_id", "tenor_years", "spread_bp", "as_of"), quote_rows)
    write_csv(output_dir / "position.csv", ("position_id", "book", "security_id", "side", "notional", "coupon_bp", "as_of"), position_rows)
    write_csv(output_dir / "clo_loan.csv", ("loan_id", "pool_id", "par", "spread_bp", "rating", "maturity"), loan_rows)
    write_csv(output_dir / "base_curves.csv", ("security_id", "bucket", "series_id", "oas_bp", "multiplier",
                                                 "spread_1y", "spread_3y", "spread_5y", "spread_7y", "spread_10y"),
              [tuple(row[k] for k in ("security_id", "bucket", "series_id", "oas_bp", "multiplier",
                                      "spread_1y", "spread_3y", "spread_5y", "spread_7y", "spread_10y"))
               for row in curve_rows])
    floor_hits = sum(row["multiplier"] <= 0.5 for row in curve_rows)
    cap_hits = sum(row["multiplier"] >= 2.0 for row in curve_rows)
    generation_report = {
        "seed": seed,
        "as_of": as_of.isoformat(),
        "base_curve_count": len(curve_rows),
        "multiplier_floor": 0.5,
        "floor_hits": floor_hits,
        "multiplier_cap": 2.0,
        "cap_hits": cap_hits,
    }
    (output_dir / "generation_report.json").write_text(
        json.dumps(generation_report, indent=2, sort_keys=True) + "\n", encoding="utf-8")
    return {"issuers": issuer_rows, "securities": security_rows, "quotes": quote_rows,
            "positions": position_rows, "loans": loan_rows, "curves": curve_rows,
            "as_of": as_of.isoformat(), "generation_report": generation_report}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--seed", type=int, default=None)
    parser.add_argument("--as-of", type=date.fromisoformat)
    parser.add_argument("--oas-csv-dir", type=Path, default=Path("data/fred"))
    parser.add_argument("--output-dir", type=Path, default=Path("data/synthetic"))
    parser.add_argument("--config", type=Path, default=Path(__file__).with_name("config.json"))
    args = parser.parse_args()
    config = json.loads(args.config.read_text(encoding="utf-8"))
    seed = config["seed"] if args.seed is None else args.seed
    result = generate(args.output_dir, args.oas_csv_dir, seed, args.as_of)
    report = result["generation_report"]
    print(f"Multiplier floor hits (0.5): {report['floor_hits']}; cap hits (2.0): {report['cap_hits']} "
          f"({report['base_curve_count']} base curves)")


if __name__ == "__main__":
    main()
