# Model documentation

## Purpose and scope

This model is a personal build for a synthetic CDS book. It demonstrates a simplified CDS curve and position-risk calculation, historical credit spread VaR/ES, backtesting, and hypothetical spread stresses. It is not a pricing library for live trading or a complete credit model.

## Conventions

- **Signs:** a protection buyer has positive CS01 (value gain when spreads widen) and a seller negative. A buyer's position value is positive only when the par spread is above the coupon. The pricer's JTD is the position's gain on default (buyer `N(1−R) − V`, seller the opposite). JTD limit and breach figures use the negative of the per-name sum, so a positive number is a loss. Limit checks compare CS01 by absolute value while returning its signed value; see [LIMITS](LIMITS.md).
- **Units:** VaR, ES, and JTD use configured book-currency units; CS01 uses book-currency per bp. See [UNITS](UNITS.md).
- **Historical estimators:** the estimation window is the latest 500 daily losses up to the as-of date, sorted from largest to smallest. VaR at confidence level α is the loss at rank `k = ceil(n × (1 − α))`; expected shortfall is the mean of the largest `k` losses. Thus the build uses rank 5 for 99% VaR, rank 13 for 97.5% ES, and rank 5 for 99% ES.
- **Backtest:** 250 observations are tested. Each day's VaR is based on the preceding 500 days, excluding the observation being tested. An exception is a loss strictly greater than that day's VaR. The Kupiec proportion-of-failures statistic is compared with a one-degree-of-freedom chi-square distribution; the traffic-light bands are green for 0–4 exceptions, amber for 5–9, and red for 10 or more.
- **Timing:** Positions and base quotes are fixed at the as-of date. Each historical day's OAS change is applied to them with no carry or ageing, and P&L is shocked value less base value. The backtest therefore uses hypothetical P&L of today's book, not realised P&L.

## K1 CDS curve and position model

Inputs are an as-of date, par spread quotes at 1Y, 3Y, 5Y, 7Y, and 10Y, recovery, and a flat continuously compounded rate. The model uses piecewise-constant hazard rates by tenor interval, exponential discounting, and survival derived from integrated hazard. The bootstrap solves tenor by tenor with earlier hazards held fixed.

The premium leg uses quarterly payments with accrual `α = 0.25`, including accrual-on-default. The protection leg is integrated on a monthly grid. Defaults are discounted at grid midpoints. The model uses recovery of 40% and a flat rate of 4% by default. Position value is notional times par-spread less contract-coupon, multiplied by RPV01 and signed by protection side. CS01 is obtained by bumping the quote set and rebuilding the curve. JTD follows the pricer gain-on-default sign convention above.

The hazard constraint is `λ ∈ [0, 5]`. A bootstrap that has no root within that interval fails. A synchronous route returns HTTP 422 with the tenor and whether the needed hazard is below or above the supported range. An asynchronous run is accepted with HTTP 202 and then stored as FAILED with the problem detail. Scenarios are not removed from the historical sample.

### Simplifications relative to the ISDA standard model

The model uses fixed quarterly accrual instead of ACT/360 day counts and IMM dates, a flat discount rate rather than a full discount curve, a monthly midpoint grid for protection, and a simplified accrual-on-default approximation. These are deliberate simplifications; this implementation should not be read as ISDA-standard pricing.

## C2 risk-factor proxy

Public FRED ICE BofA OAS observations are bond-index spreads, not CDS spreads. Each day's change in the name's rating-bucket OAS is applied as an absolute parallel shift to all five CDS par quotes, then the curve is rebuilt and the book fully revalued. The OAS-as-CDS proxy is the main model limit: CDS–bond basis and tenor-shape changes are not modelled.

Shocked quotes have a 1 bp floor. When a quote reaches the floor, the realised tightening is smaller than the OAS change and that scenario's P&L move is understated. Runs count and report these floor hits. Real CDS curves can invert under stress, which this proxy/book construction does not capture.

The hazard bound `λ ≤ 5` is tested against the seeded historical scenario set and the specified stresses; it is not guaranteed for arbitrary curves. A successful test of the build set does not establish a universal feasibility guarantee.

## Backtest and sensitivity comparison

The backtest reports exception count, Kupiec statistic and p-value, and traffic-light zone. Sensitivity P&L is the sum of bucketed CS01 times each bucket shift; it is compared with full revaluation. Their difference reflects convexity and other nonlinear effects and excludes JTD. BUILD full-book results as of `2026-12-03`, seed `20261206`, were VaR_99 `1,316,082.02`, ES_975 `1,397,153.16`, ES_99 `1,678,629.61`, sensitivity VaR_99 `1,318,751.69`, sensitivity ES_975 `1,417,098.09`, maximum run λ `0.343`, and 0 floor hits. The detailed findings, including the separate guard-stage maximum hazard and stress P&L, are in [FINDINGS](FINDINGS.md).

## Stress scenarios

The hypothetical stresses are: investment grade +100 bp / high yield +300 bp; investment-grade / high-yield decompression of +25 bp / +250 bp; and default of the largest-JTD name. Investment grade comprises AA, A, and BBB; high yield comprises BB, B, and CCC. These are deterministic scenarios, not forecasts.

## Limits and breach identifiers

Synthetic measures, thresholds, comparison rules, and breach-id construction are documented in [LIMITS](LIMITS.md). CS01 is compared by absolute value; the signed figure remains visible. The single-name JTD threshold was selected against the synthetic book's distribution so the demo produces a small set of breaches; it is not an externally calibrated appetite.

## K2 CLO waterfall

K2 projects a static loan pool quarterly and pays four classes (A, B, C, and Equity) with no reinvestment period. Interest pays the senior fee, A interest, the A coverage test, B interest, the B coverage test, C interest, then Equity. Principal pays A, B, C, then Equity in order.

OC and IC ratios use end-of-period collateral plus principal proceeds and beginning-of-period class balances, so a quarter's result is fixed before any payment. An OC failure diverts interest up to the cure amount; an IC failure diverts all remaining interest at that step. Diversions are capped at the balance they repay. The CCC balance above 7.5% of the pool is carried at a price of 70.

Limits: loans repay as bullets at maturity; annual default and prepayment rates are converted to constant quarterly rates; recoveries arrive in the default quarter; unpaid interest is reported but not deferred or capitalised; equity is assumed bought at par for the IRR. K2 is a library module and is not exposed through the REST API. Rules and fixtures are in [K2 fixtures and rules](K2_fixtures_check.md).

## Next model version

Planned extensions are a one-factor Gaussian copula tranche-loss model, a Christoffersen independence test, historical stress windows where data history permits, a CCC-wave link from C2 to K2, a tranche-loss endpoint, and OAuth 2.0 resource-server support. Exact heterogeneous-pool recursion is also identified as a later oracle. Planned service work covers multi-instance deployment, PostgreSQL primary/replica failover, health/readiness probes, run metrics and alerts, SLOs, an operator runbook, backups, and a restore test. These are next-version items, not capabilities claimed here.
