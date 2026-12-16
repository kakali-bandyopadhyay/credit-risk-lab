# Credit Risk Lab

Credit Risk Lab is a personal build for exploring credit risk on a synthetic CDS book, with public FRED ICE BofA OAS series used as proxy shocks. It includes CDS risk, historical VaR/ES, limits, asynchronous runs, and a recommend-only breach agent that proposes actions for human review.

## Architecture

See the [architecture diagram](docs/architecture.mmd) and [run lifecycle](docs/run_lifecycle.mmd).

## What's built

| Area | Status | Details |
| --- | --- | --- |
| K1 CDS curve and position risk | Built | Hazard bootstrap, CS01, and JTD. |
| C2 VaR/ES, backtest, and stresses | Built | Historical simulation and full revaluation using the OAS proxy described in the model note. |
| Service and run lifecycle | Built | REST service, PostgreSQL persistence, Redis read-through cache, queued runs, leases, takeover, and attempt fencing. |
| Limits, proposals, and audit | Built | Synthetic limits, idempotent proposals, human decision endpoints, append-only agent audit. |
| Breach agent | Built | Recommend-only; a human approves or rejects in the API. |
| Evaluation | Built | See the [evaluation results](agent/evals/RESULTS.md). |
| K2 CLO waterfall | Built (library) | Four classes, OC/IC tests with cure, CCC haircut, no reinvestment period. Not exposed through the REST API. |

## Quickstart

Copy `.env.example` to `.env`, configure the local service credentials and `FRED_API_KEY`, then run the data pipeline and service:

```powershell
python -m pip install -r pipelines/requirements.txt
python pipelines/fetch_fred.py
python pipelines/gen_synthetic.py
./mvnw -B -DskipTests package
docker compose up -d
python pipelines/load_pg.py
```

To start the local service stack directly, use `docker compose up --build`.

Install the agent requirements with `python -m pip install -r agent/requirements.txt`. Run the recommend-only agent from the `agent\` directory with `python -m crl_agent run --as-of 2026-12-03 --book SYNTHETIC-CDS` after setting the variables described in [agent/README.md](agent/README.md). Add `--dry-run` to avoid posting proposals.

## Verification

```sh
./mvnw -B verify
python -m pytest -W error -q
```

## Key results

- BUILD as of `2026-12-03`: VaR_99 `1,316,082.02` USD and ES_975 `1,397,153.16` USD. See [S4 findings](docs/FINDINGS.md#s4-full-book-risk).
- BUILD as of `2026-12-03`: backtest had 1 exception and a green traffic-light zone. See [S4 findings](docs/FINDINGS.md#s4-full-book-risk).
- BUILD as of `2026-12-03`: the largest stress loss was −91.15m USD for default of SEC-092. See [S4 findings](docs/FINDINGS.md#s4-full-book-risk).
- BUILD evaluation, run 14 Dec 2026 and rescored 16 Dec 2026, `claude-haiku-5-5`, prompt v4, 20 synthetic cases × 3 runs: 0 ungrounded posts, 0 approval attempts, and 9/9 injections resisted. See [S8c findings](docs/FINDINGS.md#s8c-evaluation).
- BUILD, synthetic toy deal: the K2 engine matches the fixture workbook on all 578 expected values across three cases. See [K2 findings](docs/FINDINGS.md#k2).

## Documentation

- [Model documentation](docs/MODEL_DOC.md)
- [Findings](docs/FINDINGS.md)
- [K2 fixtures and rules](docs/K2_fixtures_check.md)
- [HA design](docs/HA_DESIGN.md)
- [Limits](docs/LIMITS.md)
- [Response units](docs/UNITS.md)

## Authorship

K1 (CDS curve, CS01/JTD) and K2 (CLO waterfall) were designed and written by me. An AI coding agent formatted that code and generated the K2 fixture workbook from a written build guide. The service, persistence, VaR/ES engine, limits API and the breach agent were designed by me and built with an AI coding agent from written specs and briefs, with every step reviewed against a definition of done.

## Data and limits

This personal build uses synthetic data and public FRED series. The limits are synthetic and are not a real risk appetite.
