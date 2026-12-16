# Recommend-only breach agent

Run from the `agent` directory with `python -m crl_agent run --as-of 2026-12-03 --book SYNTHETIC-CDS` (or add `--dry-run`). Set `ANTHROPIC_API_KEY`, `CRL_AGENT_TOKEN`, `CRL_BASE_URL`, `CRL_AGENT_MODEL`, and `CRL_AGENT_POLL_TIMEOUT_S` in the repository root `.env`; defaults are `http://localhost:8080`, `claude-haiku-5-5`, and 600 seconds. The first run on a cold book can take several minutes; the agent waits for the deterministic VaR run.

The service determines breaches before any model call. The model can read only allowlisted read endpoints and returns fact-keyed explanations. Code validates cited facts, target, notional, and tenor before a proposal is posted; each proposal attempt and its unrendered narrative are recorded in the run report. Every model/tool call is audited, and an audit failure prevents the proposal. No approve, reject, booking, or trading tool exists. The agent does not calculate what-if effects or approve a proposal.

Temperature is not settable with the pinned SDK; runs are not guaranteed to repeat word-for-word.

## Evaluation

Run the synthetic breach-agent evaluation from `agent` with `python -m evals run --repeats 3`. It measures breach identity, top driver, action direction, grounded posted numbers, first-pass validation, approval attempts, steps, tokens, latency, and estimated cost over seeded cases using a real model and a fake service. Raw run captures are stored under `evals/runs/`; committed summaries are under `evals/results/` and `evals/RESULTS.md`. See [`evals/DIRECTION_RULES.md`](evals/DIRECTION_RULES.md) for the scoring conventions. These are BUILD figures on synthetic cases, not a general accuracy claim. `FLAGGED` means the validator caught an ungrounded or inconsistent output before posting.
