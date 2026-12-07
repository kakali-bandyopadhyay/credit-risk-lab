# S3 data and service contracts

## Pipeline

1. `fetch_fred.py` fetches the six disjoint rating bucket series listed in the spec, logs the date range for each and writes `data/spread_history.csv`. FRED values are converted from percent to basis points.
2. `gen_synthetic.py` uses an explicit `--as-of` date or finds the latest date common to all six series. With seed `20261206`, it creates 125 names, a base CDS curve per name, a one-position-per-name synthetic book, and a separate 100m CLO loan pool. The six buckets contain 10 AA, 25 A, 40 BBB, 25 BB, 18 B and 7 CCC names.
3. `load_pg.py` truncates and loads the tables in one PostgreSQL transaction using `COPY`. An error rolls the transaction back, so re-running the same data produces the same contents.

Security rows use half-open valid and recorded ranges. `security_as_of(id, valid_at, known_at)` implements the two-time query. For a correction, `replace_security_timeline(id, versions)` closes the current recorded versions and inserts a complete corrected valid-time timeline. It does not update business fields in place. The exclusion constraint rejects overlapping valid and recorded intervals.

## Curves and synchronous CDS risk

`POST /api/v1/curves` accepts `asOf`, `quotes` (`tenorYears`, `spreadBp`), and optional decimal `recovery` and `rate`. Quotes are sorted by tenor and decimals are normalized to six places before canonical JSON hashing. The id includes model version. An insert returns 201; an identical request returns 200; a digest collision with different canonical input returns 409. `GET /api/v1/curves/{curveId}` uses Redis key `curve:{curveId}` for 24 hours and PostgreSQL as the source of truth. Redis connection loss falls back to PostgreSQL.

`POST /api/v1/risk/cds` accepts the same curve inputs plus `positions` with `positionId`, `side`, `notional`, `couponBp` and `tenorYears`. It returns MTM, RPV01, parallel and bucketed CS01, and JTD. Hazard range failures map to RFC 9457 Problem Details with status 422 and the tenor and side.

## Asynchronous run lifecycle

The `/var/runs`, `/stress/runs` and `/clo/runs` endpoints share run-id hashing, admission, queueing, leases, retries, takeover and attempt fencing. New work is admitted before its row is inserted (4 workers plus 16 queue slots by default). Existing duplicates do not consume slots. `GET /api/v1/runs/{runId}` is the E2 status route and includes `queued`, `stale`, timestamps, attempt and terminal results or the stored Problem Detail. Results are read only for the run's current attempt and SUCCEEDED status.

Production C2 and K2 handlers are not part of S3. A POST for a run kind without a registered `RunHandler` returns 501 with type `urn:crl:problem:not-implemented` before lookup or admission and does not insert a run row. The integration tests register fake `var` and `stress` handlers to exercise the shared lifecycle.
