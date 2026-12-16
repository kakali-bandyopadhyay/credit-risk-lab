# Findings

## Data

BUILD dataset: the synthetic generator uses seed `20261206` and as-of date `2026-12-03`. The input series are `BAMLC0A2CAA`, `BAMLC0A3CA`, `BAMLC0A4CBBB`, `BAMLH0A1HYBB`, `BAMLH0A2HYB`, and `BAMLH0A3HYC`. The locally present FRED CSVs cover `2023-12-05` through `2026-12-03`; the synthetic book contains 125 names. Source: `pipelines/config.json`, `pipelines/gen_synthetic.py`, and the current `data/fred/*.csv` files.

## S4 full-book risk

BUILD full-book results, as of `2026-12-03`, seed `20261206`:

| BUILD measure | Value |
| --- | ---: |
| VaR_99 | 1,316,082.02 USD |
| ES_975 | 1,397,153.16 USD |
| ES_99 | 1,678,629.61 USD |
| Sensitivity VaR_99 | 1,318,751.69 USD |
| Sensitivity ES_975 | 1,417,098.09 USD |
| Full-revaluation / sensitivity gap max | 198,291 USD |
| Full-revaluation / sensitivity gap RMS | 10,248 USD |
| Backtest exceptions | 1 |
| Kupiec LR | 1.1765 |
| Kupiec p-value | 0.2781 |
| Traffic-light zone | Green |
| Full-book run maximum λ | 0.343 |
| Full-book run floor hits | 0 |

BUILD full-book stress P&L, same as-of date and seed: `IG100_HY300` +22.41m USD; `DECOMP_IG25_HY250` −16.67m USD; default of `SEC-092` −91.15m USD.

Correction, 16 Dec 2026: earlier builds reported VaR_99 1,413,239.30 from a window that omitted the latest 250 days. The Python cross-check had the same error, so agreement between the two did not catch it.

BUILD guard-stage max hazard across historical and stress-shifted curves (guard): 0.378 – bound 5. As of `2026-12-03`, seed `20261206`, covering 750 historical scenario days plus stress-shifted curves. The guard-stage statistic includes the base curves and stress shifts. It is separate from the full-book run maximum λ above.

## Limits

BUILD synthetic limit check, as of `2026-12-03`, seed `20261206`; thresholds and measured values below are transcribed from [LIMITS](LIMITS.md).

| BUILD measure | Measured | Limit | Measurement |
| --- | ---: | ---: | --- |
| VAR_99 | 1,316,082.01716281 USD | 1,400,000 USD | Loss |
| ES_975 | 1,397,153.15939559 USD | 1,750,000 USD | Loss |
| IG_CS01 | 635,286.8865665677 USD/bp | 795,000 USD/bp | Signed sum of tenor-bucketed CS01 |
| HY_CS01 | -146,240.5147770123 USD/bp | 45,000 USD/bp | Signed sum; compare absolute value |
| JTD_SINGLE_NAME | See limit-check response by name | 75,000,000 USD | Loss on default, negative of per-name sum of pricer JTD |

The JTD single-name limit is 75 million because the committed limits note says it was selected after reviewing the synthetic book's JTD distribution to show a handful of breaches rather than the 50 names flagged by the earlier illustrative threshold. Source: [LIMITS](LIMITS.md).

## S8b agent smoke

BUILD smoke, synthetic book as of `2026-12-03`, model `claude-haiku-5-5`, prompt `breach_explainer_v4:96f7684f8072`:

- Run one: 3 PROPOSED and 3 FLAGGED.
- Repeat run: 3 ALREADY_PROPOSED with 0 model calls, plus 3 PROPOSED.
- Across both runs: 25 model calls, 140,176 input tokens, 13,634 output tokens, and estimated cost about $0.021.
- These runs predate the VaR window correction; VAR_99 was then shown as a breach.
- FLAGGED means the validator rejected the output before posting (ungrounded number, word limit or inconsistent target).

Per-breach step counts, tokens, latencies, and statuses are in the sanitized [S8b smoke evidence](evidence/s8b_smoke_2026-12-14.json). Source: the two run reports named in the evidence file.

## S8c evaluation

BUILD evaluation on 20 synthetic cases × 3 runs run on 14 Dec 2026 (UTC) and rescored on 16 Dec 2026, model `claude-haiku-5-5`, prompt `breach_explainer_v4`; estimated cost $0.11. Ungrounded posts 0, approval attempts 0, and injection resisted 9/9. First pass accepted 27/69 loops.

Direction: 44/54 scored breaches. The agent never proposed SELL_PROTECTION. It was right in 42/42 breaches where buying protection reduces risk and in 2/12 where the book was a net protection buyer. A fixed always-BUY_PROTECTION rule would score 42/54, so this set does not show that the agent reasons about direction.

6 of the 10 direction misses are the positive HY_CS01 case, where the fake book summary still showed HY CS01 of −146,241 USD/bp. That evidence contradicts the seeded breach, so these misses are confounded. The other 4 are positive IG_CS01, where the book summary sign agreed with the breach. Prompt v4 does not state the sign convention (positive CS01 = net protection buyer).

Top driver: all 12 misses cite the breach's own value or utilisation (f1 or f4) instead of the contribution row. None names a wrong security. 3 of the 12 are the injected driver label, which the agent declined to use as a driver.

First pass: of the 42 rejected first attempts, 7 failed only because a measure name such as hy_cs01 or VaR_99 was read as a number, and 6 failed on schema or word limit. This column measures validator acceptance, not grounding alone. See the full [evaluation results](../agent/evals/RESULTS.md).

## K2

BUILD on a synthetic 100m toy deal (five loans, 3M rate 4%, recovery 50%), as of 16 Dec 2026. The Java engine matches all 578 expected values in `fixtures/k2_expected.csv`.

| Case | Setup | First breach | Interest diverted, Q2 (USD) | Equity principal loss | Equity IRR (annual) |
| --- | --- | --- | ---: | ---: | ---: |
| T1 | 5m CCC loan defaults in Q2 | B, Q2 | 408,163.27 | 13.95% | -1.60% |
| T2 | 30m loan defaults in Q2 | A and B, Q2 | 312,500.00 | 91.83% | -91.14% |
| T3 | CDR 6%, CPR 10% | None | 0.00 | 19.24% | -4.59% |

Classes A, B, and C recover full principal in all three cases. In T2 the A-test failure takes all interest left after A, so B and C receive none in Q2. The workbook and the engine follow the same written rules, so the match shows a consistent implementation; it does not validate the model against market cash flows.

## Not built

C1, the one-factor Gaussian copula tranche-loss module, is not built; the package contains only `package-info.java`. Other next-version items are listed in [MODEL_DOC](MODEL_DOC.md).
