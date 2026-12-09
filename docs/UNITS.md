# API units

All book-denominated values use `crl.book.currency` (default `USD`). The configured value must be an uppercase ISO 4217 currency code. The corresponding currency-per-basis-point unit is formed as `<currency>/bp`.

## Unit vocabulary

| Code | Meaning | Used for |
|---|---|---|
| `USD` | Currency amount in the configured book currency | VaR, ES, P&L, MTM, JTD, losses, contributions, notional |
| `USD/bp` | Currency change per +1 bp spread move | Parallel and bucketed CS01 |
| `bp` | Basis points | Coupon, quoted spreads, stress shifts |
| `decimal_rate` | Rate as a decimal (0.0071 = 71 bp) | `parSpread`, `CurveRequest.rate` |
| `annuity_factor` | Risky PV01 per unit notional (premium annuity factor) | `rpv01` |
| `per_year` | Hazard intensity per year | Hazard rates, `MAX_HAZARD` |
| `probability` | Value from 0 to 1 | Survival, `KUPIEC_PVALUE` |
| `statistic` | Dimensionless test statistic | `KUPIEC_LR` |
| `count` | Integer count | `BACKTEST_EXCEPTIONS`, `FLOOR_HITS`, run attempt |
| `code` | Enumerated code | `TRAFFIC_LIGHT` |
| `years` | Year fraction | Tenors |

## Run measure registry

| Measures | Unit |
|---|---|
| `VAR_99`, `VAR_99_SENS`, `ES_975`, `ES_975_SENS`, `ES_99`, `BACKTEST_VAR`, `SCENARIO_LOSS`, `VAR_CONTRIBUTION`, `PNL_GAP_MAX`, `PNL_GAP_RMS`, `STRESS_PNL`, `STRESS_PNL_BY_BUCKET` | Configured book currency |
| `BACKTEST_EXCEPTIONS`, `FLOOR_HITS` | `count` |
| `KUPIEC_LR` | `statistic` |
| `KUPIEC_PVALUE` | `probability` |
| `MAX_HAZARD` | `per_year` |
| `TRAFFIC_LIGHT` | `code` |

The registry is exhaustive for the current VaR and stress handlers. An unregistered measure fails when results are written. CLO measures are not registered because the `/clo/runs` engine is not implemented; extend the registry when CLO runs are wired.

`TRAFFIC_LIGHT` encodes `0` as green (0–4 exceptions), `1` as amber (5–9), and `2` as red (10 or more).
