# Credit Risk Lab

Private synthetic credit-risk-lab build. See `docs/architecture.mmd` and [`docs/S3_data_and_service.md`](docs/S3_data_and_service.md) for the data and service contracts.

## Local services

Copy `.env.example` to `.env`, then run `docker compose up --build`. The service health endpoint is `/actuator/health`.

## Verification

Run `./mvnw -B verify` and `python -m pytest -W error -q` from the repository root.

## Data pipeline

Set `FRED_API_KEY` in `.env`, then from the repository root run:

```powershell
python -m pip install -r pipelines/requirements.txt
python pipelines/fetch_fred.py
python pipelines/gen_synthetic.py
./mvnw -B -DskipTests package
docker compose up -d
python pipelines/load_pg.py
```

The generated data is synthetic. FRED's ICE BofA OAS observations are converted from percentage points to basis points before they are written to `data/spread_history.csv`. Generated files stay under ignored `data/`.

## Service endpoints

- `POST /api/v1/curves` stores a bootstrapped curve idempotently; `GET /api/v1/curves/{curveId}` reads Redis first and falls back to PostgreSQL.
- `POST /api/v1/risk/cds` returns synchronous K1 position risk.
- `POST /api/v1/{var,stress,clo}/runs` accepts asynchronous runs; `GET /api/v1/runs/{runId}` returns status and terminal output. Run lifecycle and persistence are implemented; C2 and K2 processors are wired in their later sessions.
- `GET /actuator/health` reports service health.
- `GET /api/v1/limits`, `/api/v1/limits/check`, and `/api/v1/limits/contributions` expose configured synthetic limits, deterministic breaches, and available drivers.
- `GET /api/v1/book/summary` returns position count, CS01 totals, and gross notional.
- `GET /api/v1/proposals` lists proposals; `POST /api/v1/proposals` creates an agent proposal. Human approval is at `POST /api/v1/proposals/{id}/approve` or `/reject`.
- `POST /api/v1/agent/audit` appends audit entries; `GET /api/v1/agent/audit` reads them.

Agent and approver writes use the `X-CRL-Token` header. Set `CRL_AGENT_TOKEN` and `CRL_APPROVER_TOKEN` in the local environment; the example file intentionally leaves both values blank.

See [`docs/LIMITS.md`](docs/LIMITS.md) and [`docs/UNITS.md`](docs/UNITS.md) for definitions and units.

See [`agent/README.md`](agent/README.md) for the recommend-only breach agent.
