# Credit Risk Lab

Scaffold for the private credit-risk-lab project. See `docs/architecture.mmd` and the project specification for the planned model scope.

## Local services

Copy `.env.example` to `.env`, then run `docker compose up --build`. The service health endpoint is `/actuator/health`.

## Verification

Run `./mvnw -B verify` and `python -m pytest -W error -q` from the repository root.

The application and pipeline modules are scaffolds; model implementations and fixtures are added in later project sessions.
