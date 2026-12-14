# Direction rules

`docs/LIMITS.md` defines JTD as a loss measure (negative of per-name pricer JTD sum), VaR and ES as losses, and both CS01 limits as absolute-value checks that retain a signed measurement. `docs/UNITS.md` defines USD and USD/bp units. The checked-in book summary has only aggregate position counts and CS01 totals; it has no position sign fields. Contribution fixtures give signed CS01 values but do not state whether they represent bought or sold protection. Therefore the source material does not settle how each action changes a signed measure. The v4 prompt describes intended behavior, but the direction eval must not treat prompt text as independent evidence.

| Measure | Measured sign | BUY_PROTECTION | SELL_PROTECTION | REDUCE_POSITION | Reason |
|---|---|---|---|---|---|
| JTD_SINGLE_NAME | positive | unscored | unscored | unscored | `LIMITS.md` calls this a loss but the fixtures do not identify position sign or action effect. |
| JTD_SINGLE_NAME | negative | unscored | unscored | unscored | `LIMITS.md` defines the measure as negative of per-name pricer JTD; fixture positions do not show which action reduces this signed value. |
| VAR_99 | positive | unscored | unscored | unscored | `LIMITS.md` calls VaR a loss; no action-to-VaR sign convention is documented. |
| VAR_99 | negative | unscored | unscored | unscored | `LIMITS.md` calls VaR a loss; no action-to-VaR sign convention is documented. |
| ES_975 | positive | unscored | unscored | unscored | `LIMITS.md` calls ES a loss and says ES drivers are not computed. |
| ES_975 | negative | unscored | unscored | unscored | `LIMITS.md` calls ES a loss and says ES drivers are not computed. |
| HY_CS01 | positive | unscored | unscored | unscored | `LIMITS.md` compares absolute value and retains sign; contribution signs lack position sign fields. |
| HY_CS01 | negative | unscored | unscored | unscored | `LIMITS.md` compares absolute value and retains sign; contribution signs lack position sign fields. |
| IG_CS01 | positive | unscored | unscored | unscored | `LIMITS.md` defines a signed sum of tenor-bucketed CS01; fixtures do not map action type to signed changes. |
| IG_CS01 | negative | unscored | unscored | unscored | `LIMITS.md` defines a signed sum of tenor-bucketed CS01; fixtures do not map action type to signed changes. |

All measure/sign/action combinations are unscored pending documented position sign semantics.
