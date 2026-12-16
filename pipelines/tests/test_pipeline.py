from __future__ import annotations

import csv
import json
import os
from decimal import Decimal
from pathlib import Path

import psycopg
import pytest

from pipelines import fetch_fred, gen_synthetic, load_pg
from pipelines.crosscheck_kupiec import crosscheck, expected_shortfall, read_losses, tail_count, value_at_risk

ROOT = Path(__file__).parent
SERIES = fetch_fred.SERIES


def write_oas_fixture(directory: Path) -> None:
    directory.mkdir(parents=True, exist_ok=True)
    for i, series_id in enumerate(SERIES):
        with (directory / f"{series_id}.csv").open("w", newline="", encoding="utf-8") as stream:
            writer = csv.writer(stream)
            writer.writerow(("date", "oas_bp"))
            writer.writerow(("2026-12-04", 75 + i * 25))


def read_rows(path: Path) -> list[dict[str, str]]:
    with path.open(newline="", encoding="utf-8") as stream:
        return list(csv.DictReader(stream))


def test_fred_parser_uses_fixture_sorts_rows_and_converts_to_basis_points():
    payload = json.loads((ROOT / "fixtures" / "fred_observations.json").read_text(encoding="utf-8"))
    assert fetch_fred.parse_observations(payload) == [
        ("2026-12-03", 80.0),
        ("2026-12-04", 125.0),
    ]


def test_fetch_writes_one_csv_per_series_and_reports_date_range(tmp_path, monkeypatch, capsys):
    monkeypatch.setattr(fetch_fred, "fetch_series", lambda series, key: [("2026-01-02", 100.0), ("2026-01-03", 110.0)])
    monkeypatch.setattr("sys.argv", ["fetch_fred.py", "--output-dir", str(tmp_path), "--env-file", str(tmp_path / "absent.env")])
    monkeypatch.setenv("FRED_API_KEY", "fixture-key")
    fetch_fred.main()
    assert sorted(p.name for p in tmp_path.glob("*.csv")) == sorted(f"{s}.csv" for s in SERIES)
    assert "2026-01-02 through 2026-01-03" in capsys.readouterr().out


def test_generator_is_deterministic_and_obeys_base_curve_spec(tmp_path):
    oas_dir = tmp_path / "oas"
    write_oas_fixture(oas_dir)
    first = gen_synthetic.generate(tmp_path / "one", oas_dir, 2412)
    second = gen_synthetic.generate(tmp_path / "two", oas_dir, 2412)
    assert first == second
    assert first["as_of"] == "2026-12-04"
    assert len(first["issuers"]) == len(first["securities"]) == 125
    assert len(first["quotes"]) == 125 * 5
    counts = {bucket: sum(row["bucket"] == bucket for row in first["curves"]) for bucket, *_ in gen_synthetic.BUCKETS}
    assert counts == {"AA": 10, "A": 25, "BBB": 40, "BB": 25, "B": 18, "CCC": 7}
    assert len({row[4] for row in first["securities"]}) <= 8
    for curve in first["curves"]:
        assert 0.5 <= curve["multiplier"] <= 2.0
        spreads = [curve[f"spread_{tenor}y"] for tenor in (1, 3, 5, 7, 10)]
        assert spreads == sorted(spreads)
        assert curve["spread_5y"] == pytest.approx(curve["oas_bp"] * curve["multiplier"], rel=1e-12)
    assert sum(row[3] == "BUYER" for row in first["positions"]) == 75
    for row in first["positions"]:
        notional = Decimal(row[4])
        assert Decimal("5000000") <= notional <= Decimal("25000000")
        assert notional % Decimal("1000000") == 0
        expected_coupon = Decimal("100") if int(row[0][-3:]) <= 75 else Decimal("500")
        assert Decimal(row[5]) == expected_coupon
    assert sum(Decimal(row[2]) for row in first["loans"]) == Decimal("100000000.00")
    report = json.loads((tmp_path / "one" / "generation_report.json").read_text(encoding="utf-8"))
    output_multipliers = [float(row["multiplier"]) for row in read_rows(tmp_path / "one" / "base_curves.csv")]
    assert (report["floor_hits"], report["cap_hits"]) == (
        sum(value <= 0.5 for value in output_multipliers),
        sum(value >= 2.0 for value in output_multipliers),
    )


class FakeCopy:
    def __init__(self):
        self.payload = ""

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def write(self, value):
        self.payload += value

    def write_row(self, row):
        self.payload += ",".join(map(str, row)) + "\n"


class FakeCursor:
    def __init__(self):
        self.statement = None
        self.copy_context = FakeCopy()
        self.commands = []

    def copy(self, statement):
        self.statement = str(statement)
        return self.copy_context

    def execute(self, statement):
        self.commands.append(str(statement))


def test_loader_builds_safe_copy_payloads(tmp_path):
    csv_path = tmp_path / "issuer.csv"
    csv_path.write_text("issuer_id,name,country_code\nI-1,Issuer 001,US\n", encoding="utf-8")
    cursor = FakeCursor()
    load_pg.copy_csv(cursor, "issuer", csv_path, ("issuer_id", "name", "country_code"))
    assert cursor.statement == 'COPY "issuer" ("issuer_id", "name", "country_code") FROM STDIN WITH (FORMAT CSV, HEADER TRUE)'
    with csv_path.open(newline="", encoding="utf-8") as source:
        assert cursor.copy_context.payload == source.read()
    with pytest.raises(ValueError):
        load_pg.copy_statement("issuer; DROP TABLE issuer", ("issuer_id",))

    fred_dir = tmp_path / "fred"
    write_oas_fixture(fred_dir)
    spread_cursor = FakeCursor()
    load_pg.copy_spread_history(spread_cursor, fred_dir)
    assert spread_cursor.statement == "COPY spread_history (series_id, date, oas_bp) FROM STDIN WITH (FORMAT CSV)"
    copied = [line.split(",") for line in spread_cursor.copy_context.payload.splitlines()]
    assert len(copied) == 6
    assert copied[0] == [next(iter(SERIES)), "2026-12-04", "75"]


def test_independent_kupiec_crosscheck_recomputes_rolling_var_from_losses():
    losses = [float(i) for i in range(500)] + [100.0] * 250
    result = crosscheck(losses)
    assert tail_count(500, .99) == 5
    assert tail_count(500, .975) == 13
    assert value_at_risk(losses[-500:], .99) == 495.0
    assert expected_shortfall(losses[-500:], .975) == pytest.approx(493.0)
    assert result["VaR_99"] == 495.0
    assert result["ES_975"] == pytest.approx(493.0)
    assert result["ES_99"] == 497.0
    assert result["exceptions"] == 0
    assert result["LR"] == pytest.approx(5.025167926750726)
    assert 0 < result["p_value"] < 1


def test_portfolio_window_uses_latest_losses():
    losses = [float(i) for i in range(750)]
    result = crosscheck(losses)
    assert value_at_risk(losses[-500:], .99) == 745.0
    assert value_at_risk(losses[:500], .99) == 495.0
    assert result["VaR_99"] == 745.0
    assert result["ES_975"] == pytest.approx(743.0)
    assert result["ES_99"] == 747.0


def test_committed_full_book_export_matches_independent_python_oracle():
    fixtures = Path(__file__).with_name("fixtures")
    expected = json.loads((fixtures / "c2_backtest_expected.json").read_text(encoding="utf-8"))
    losses = read_losses(fixtures / "c2_backtest_export.csv")
    assert len(losses) == 750
    actual = crosscheck(losses)
    for key, wanted in expected.items():
        assert abs(actual[key] - wanted) <= 1e-8, key


@pytest.mark.skipif(not os.environ.get("DB_URL"), reason="DB_URL is not set")
def test_loader_database_round_trip_in_rollback_only_temp_schema(tmp_path):
    """Optional DB check is isolated by temp tables and rolled back at test end."""
    oas_dir, synthetic = tmp_path / "fred", tmp_path / "synthetic"
    write_oas_fixture(oas_dir)
    gen_synthetic.generate(synthetic, oas_dir, 2412)
    dsn = os.environ["DB_URL"].removeprefix("jdbc:")
    with psycopg.connect(dsn) as conn:
        for statement in (
            "CREATE TEMP TABLE issuer (issuer_id text primary key, name text, country_code char(2))",
            "CREATE TEMP TABLE security (security_id text, issuer_id text, name text, rating text, sector text, valid_from date, valid_to date, recorded_from timestamptz default now(), recorded_to timestamptz default 'infinity')",
            "CREATE TEMP TABLE cds_quote (security_id text, tenor_years int, spread_bp numeric, as_of date)",
            "CREATE TEMP TABLE position (position_id text, book text, security_id text, side text, notional numeric, coupon_bp numeric, as_of date)",
            "CREATE TEMP TABLE clo_loan (loan_id text, pool_id text, par numeric, spread_bp numeric, rating text, maturity date)",
            "CREATE TEMP TABLE spread_history (series_id text, date date, oas_bp numeric)",
        ):
            conn.execute(statement)
        load_pg.load_with_connection(conn, tmp_path)
        assert conn.execute("SELECT count(*) FROM issuer").fetchone()[0] == 125
        assert conn.execute("SELECT count(*) FROM spread_history").fetchone()[0] == 6
        conn.rollback()
