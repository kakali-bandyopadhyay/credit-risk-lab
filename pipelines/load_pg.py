"""Transactionally truncate and COPY the synthetic data and FRED series to PostgreSQL."""

from __future__ import annotations

import argparse
import csv
import io
import os
from pathlib import Path

import psycopg

try:
    from .fetch_fred import SERIES, load_dotenv
except ImportError:  # Supports direct script execution from the repository root.
    from fetch_fred import SERIES, load_dotenv

TABLES = (
    ("issuer", "issuer.csv", ("issuer_id", "name", "country_code")),
    ("security", "security.csv", ("security_id", "issuer_id", "name", "rating", "sector", "valid_from", "valid_to")),
    ("cds_quote", "cds_quote.csv", ("security_id", "tenor_years", "spread_bp", "as_of")),
    ("position", "position.csv", ("position_id", "book", "security_id", "side", "notional", "coupon_bp", "as_of")),
    ("clo_loan", "clo_loan.csv", ("loan_id", "pool_id", "par", "spread_bp", "rating", "maturity")),
)


def copy_statement(table: str, columns: tuple[str, ...]) -> str:
    allowed = {name: names for name, _, names in TABLES}
    if table not in allowed or columns != allowed[table]:
        raise ValueError("COPY target and columns must match the fixed table allowlist")
    cols = ", ".join(f'"{column}"' for column in columns)
    return f'COPY "{table}" ({cols}) FROM STDIN WITH (FORMAT CSV, HEADER TRUE)'


def copy_csv(cursor: psycopg.Cursor, table: str, path: Path, columns: tuple[str, ...]) -> None:
    with path.open("r", newline="", encoding="utf-8") as source:
        with cursor.copy(copy_statement(table, columns)) as copy:
            while chunk := source.read(1024 * 1024):
                copy.write(chunk)


def copy_spread_history(cursor: psycopg.Cursor, fred_dir: Path) -> None:
    with cursor.copy("COPY spread_history (series_id, date, oas_bp) FROM STDIN WITH (FORMAT CSV)") as copy:
        for series_id in SERIES:
            path = fred_dir / f"{series_id}.csv"
            with path.open(newline="", encoding="utf-8") as source:
                for row in csv.DictReader(source):
                    value = row.get("oas_bp", row.get("value"))
                    if value not in (None, "", "."):
                        payload = io.StringIO(newline="")
                        csv.writer(payload).writerow((series_id, row["date"], value))
                        copy.write(payload.getvalue())


def load(data_dir: Path, database_url: str) -> None:
    fred_dir, synthetic_dir = data_dir / "fred", data_dir / "synthetic"
    required = [fred_dir / f"{series}.csv" for series in SERIES]
    required.extend(synthetic_dir / filename for _, filename, _ in TABLES)
    missing = [str(path) for path in required if not path.is_file()]
    if missing:
        raise FileNotFoundError("missing input CSVs: " + ", ".join(missing))

    with psycopg.connect(database_url) as connection:
        load_with_connection(connection, data_dir)


def load_with_connection(connection: psycopg.Connection, data_dir: Path) -> None:
    """Load inside the caller's transaction; useful for callers that manage rollback."""
    fred_dir, synthetic_dir = data_dir / "fred", data_dir / "synthetic"
    with connection.cursor() as cursor:
        cursor.execute("TRUNCATE TABLE position, cds_quote, spread_history, clo_loan, security, issuer")
        for table, filename, columns in TABLES:
            copy_csv(cursor, table, synthetic_dir / filename, columns)
        copy_spread_history(cursor, fred_dir)


def database_url_from_env() -> str:
    dsn = os.environ.get("DATABASE_URL") or os.environ.get("DB_URL")
    if dsn:
        return dsn.removeprefix("jdbc:")
    name = os.environ.get("DB_NAME", "credit_risk_lab")
    user = os.environ.get("DB_USER", "credit_risk_lab")
    password = os.environ.get("DB_PASSWORD", "credit_risk_lab")
    host = os.environ.get("DB_HOST", "localhost")
    port = os.environ.get("DB_PORT", "5432")
    return f"postgresql://{user}:{password}@{host}:{port}/{name}"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data-dir", type=Path, default=Path("data"))
    parser.add_argument("--env-file", type=Path, default=Path(".env"))
    args = parser.parse_args()
    load_dotenv(args.env_file)
    load(args.data_dir, database_url_from_env())
    print(f"Loaded CSV data from {args.data_dir}")


if __name__ == "__main__":
    main()
