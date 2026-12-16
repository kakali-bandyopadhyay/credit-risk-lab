# Direction rules

The position-side convention comes from the pricer implementation. `CdsPricer.java:105–106` documents JTD as `side × N × (1 − R) − V` and says a protection buyer's JTD is positive when the position is worth less than the protection it would collect. `CdsPricer.java:111–112` implements that formula. `CdsPricer.java:115–117` defines parallel CS01 as the value change for quotes 1 bp wider and states, “Positive for a protection buyer.” The limit convention in `docs/LIMITS.md` defines `JTD_SINGLE_NAME` as the negative of the per-name pricer JTD sum. It also says HY and IG CS01 compare absolute value while retaining the signed result.

| Measure | Measured sign | Allowed action types that reduce the breach | Target rule |
|---|---|---|---|
| JTD_SINGLE_NAME | Loss > 0, net protection seller | BUY_PROTECTION, REDUCE_POSITION | Target the breach security or one of its positions in the contributions payload. |
| HY_CS01 / IG_CS01 | Negative, net protection seller | BUY_PROTECTION, REDUCE_POSITION | Target the HY or IG bucket, or a returned security whose contribution is negative. |
| HY_CS01 / IG_CS01 | Positive, net protection buyer | SELL_PROTECTION, REDUCE_POSITION | Target the HY or IG bucket, or a returned security whose contribution is positive. |
| VAR_99 | Any | Unscored | Rating-bucket VaR contributions do not identify a protection side. |
| ES_975 | Any | Unscored | Contributions are unavailable. |

Any other action/sign/target combination scores false. `REDUCE_POSITION` is directionally valid only when the target follows the same target rule. A CS01 security on the opposite contribution side scores false even if the action type is `REDUCE_POSITION`.
