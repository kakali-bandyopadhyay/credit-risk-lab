# K1 fixtures - built values vs the guide's reference numbers

Deliverables: `W:\Projects\credit-risk-lab\fixtures\K1_fixtures.xlsx` and `...\fixtures\k1_expected.csv` (33 rows).

Every number below was produced by the spreadsheet formulas in section 2 (recalculated with LibreOffice); the reference column is copied from the 'Claude's check' column of the guide. Nothing from the reference column is typed into the workbook.

## Case-by-case comparison

| Case | Quantity | Tenor | Built (full precision) | Guide reference | Abs diff | Rel diff |
|---|---|---|---|---|---|---|
| C1 | rpv01 | 1 | 0.965744227682 | 0.9657442277 | -1.85e-11 | 1.9e-11 |
| C1 | protection | 1 | 0.0116470824988 | 0.0116470825 | -1.19e-12 | 1.0e-10 |
| C1 | par | 1 | 120.6021446 bp | 120.602145 bp | -4.06e-07 | 3.4e-09 |
| C2 | λ | 1 | 0.00829173018695 | 0.00829173 | 1.87e-10 | 2.3e-08 |
| C2 | λ | 3 | 0.0133998019438 | 0.0133998 | 1.94e-09 | 1.5e-07 |
| C2 | λ | 5 | 0.0206494881107 | 0.02064949 | -1.89e-09 | 9.1e-08 |
| C2 | λ | 7 | 0.0216921841138 | 0.02169218 | 4.11e-09 | 1.9e-07 |
| C2 | λ | 10 | 0.0235152834135 | 0.02351528 | 3.41e-09 | 1.5e-07 |
| C3 | λ | 5 | 0.016583452725 | 0.01658345 | 2.72e-09 | 1.6e-07 |
| C4 | v | 5 | -43746.3555972 | -43,746.36 | 4.40e-03 | 1.0e-07 |
| C4 | cs01 | 5 | 4390.25769322 | 4,390.26 | -2.31e-03 | 5.3e-07 |
| C4 | npv01 | 5 | 4374.63555972 | 4,374.64 | -4.44e-03 | 1.0e-06 |
| C5 | λ | 1 | 0.082919095528 | 0.0829191 | -4.47e-09 | 5.4e-08 |
| C5 | λ | 3 | 0.0566312442448 | 0.05663124 | 4.24e-09 | 7.5e-08 |
| C5 | λ | 5 | 0.0190069721259 | 0.01900697 | 2.13e-09 | 1.1e-07 |
| C5 | λ | 7 | 0.0356084752691 | 0.03560848 | -4.73e-09 | 1.3e-07 |
| C5 | λ | 10 | 0.0246627541162 | 0.02466275 | 4.12e-09 | 1.7e-07 |
| C6 | λ | 1 | 0.016583452725 | 0.01658345 | 2.72e-09 | 1.6e-07 |
| C6 | error_bp | 3 | 14.8647240681 | +14.86 bp | 4.72e-03 | 3.2e-04 |
| C7a | λ | 1 | 0.000165834793926 | 0.00016583 | 4.79e-09 | 2.9e-05 |
| C7a | λ | 3 | 3.45460897219 | 3.45460897 | 2.19e-09 | 6.3e-10 |
| C7a | λ | 5 | 0.748328252608 | 0.74832825 | 2.61e-09 | 3.5e-09 |
| C7a | λ | 7 | 0.74832825261 | 0.74832825 | 2.61e-09 | 3.5e-09 |
| C7a | λ | 10 | 0.74832825261 | 0.74832825 | 2.61e-09 | 3.5e-09 |
| C7b | error_bp | 3 | -189.968634623 | -189.97 bp | 1.37e-03 | 7.2e-06 |

Worst relative difference: **3.2e-04**, and that is only the C6 `error_bp` row, whose reference is quoted to 2 dp (14.86 vs 14.8647). Excluding the two 2 dp-quoted error rows the worst is **2.9e-05**, i.e. every figure agrees with the reference inside the rounding of the reference column (8 significant figures).

## Solver / model checks recorded in the workbook

| Check | Result |
|---|---|
| C1 - 1Y hand calc, no Goal Seek | RPV01 0.965744227682, Prot 0.011647082499, par 120.602 bp |
| C2 - five Goal Seeks converged | max abs error = 4.94e-13 bp |
| C3 - shared-flat λ vs credit triangle | λ = 0.016583452725, 0.01/0.6 = 0.016666666667, relative -0.4993% (inside the 1% band) |
| C4 - CS01 | V = -43,746.36, V(+1bp) = -39,356.10, CS01 = 4,390.26, N·RPV01·1bp = 4,374.64, gap 0.3571% (inside 2%) |
| C5 - inverted but valid | min λ = 0.019006972126 (>= 0), max abs error = 0.00e+00 bp |
| C6 - infeasible LOW at 3Y | λ1 = 0.016583452725; with λ2 = 0 the 3Y error is +14.864724 bp (positive) -> LOW at 3Y |
| C7a - upper edge valid | λ2 = 3.454608972192 (between 2 and 5: PASS), max abs error = 3.02e-13 bp |
| C7b - upper edge fail | with λ2 pinned at 5 the 3Y error is -189.968635 bp (negative) -> HIGH at 3Y |

## How the λ cells were solved

The λ cells hold the bootstrap solution; every other cell is a live formula. They were solved by an independent bisection over the same section 2 formulas (bracket [0, 5] on the bucket hazard, residual = (par − quote)·10000 bp), to machine precision rather than Goal Seek's ~1e-9 bp stop. Column P on each sheet therefore shows residuals of ~1e-13 bp instead of exactly 0; running Goal Seek by hand (P2→0 by L2, P3→0 by L3, ...) will reproduce the same λ and leave P at +/-1e-9 rather than 1e-13. No reference number was used as an input.

## Deliberate deviations from the section 2 text (3)

1. Column A uses `=(ROW()-2)/12` instead of `=A2+1/12`. Repeatedly adding 1/12 drifts in binary (t reaches 10.000000000000002 at the last row), which can move a month across a 3Y/5Y/7Y bucket boundary; the row form is exact at every boundary.

2. The continuous rate is the defined name `r_cont`, not `r`: Excel reserves the names `r`/`c` (R1C1 shortcuts) and rejects a defined name `r`. `Inputs!B4 = 0.04`; `Inputs!B5 = 0.4` is named `Rec` as specified.

3. C4's +1bp re-run is the copy sheet `C4b` (the guide's 'copy the sheet, add 1bp to all five quotes, re-run the five Goal Seeks'); C4 reads V(+1bp) from `C4b!K14`, so the base curve stays intact on C4.

## CSV format (`k1_expected.csv`)

`case,quantity,tenor,expected,tolerance` - 33 data rows, values at full double precision, spreads as decimals (100 bp = 0.01), money in currency units, `error_bp` in basis points.

- Tolerance is **absolute** for `C1` rows (1e-10), `lambda` (1e-7), `survival` (1e-7) and `error_bp` (1e-6).
- Tolerance is **relative** for `v`, `v_1bp`, `cs01`, `npv01` (1e-6), as section 4 asks.
- `exception` rows carry the text `LOW` / `HIGH` and an empty tolerance (C6 at 3Y, C7b at 3Y).
- `survival` rows are the guide's 'Q at each tenor' for C2; §5's CdsLegsTest only needs the C1 rows.

## S1 Java (section 5)

Implemented in `crl-core`: `math.RootFinder` + `NoBracketException` + `NonConvergenceException`, `math.Bisection`, `math.Brent` (both take an optional iteration budget and raise `NonConvergenceException` instead of returning a stale guess), `cds.CdsQuote`, `cds.HazardCurve`, `cds.CdsLegs`; tests `RootFinderTest` (6), `CdsLegsTest` (4, reading the C1 rows of this CSV through the Maven test resources) and `HazardCurveTest` (6). `mvnw -q -pl crl-core test` exits 0 with 16 tests, 0 failures; the Java C1 legs match the sheet to 3.3e-16, well inside the 1e-10 tolerance.

## S2 Java (section 5 K1)

`cds.CdsBootstrapper` (one ascending pass - later buckets cannot move earlier tenors), `cds.HazardOutOfRangeException(tenor, side, f(0), f(5))`, `cds.CdsSide`, `cds.CdsPosition` and `cds.CdsPricer` (MTM, RPV01, parallel and bucketed CS01 by full revaluation, JTD). Oracle tests C2, C3, C4, C5, C6, C7a and C7b from this CSV, plus the spec's at-par CS01, sign-by-side, bucketed-additivity and JTD properties.

Solver: `new CdsBootstrapper()` runs `FallbackRootFinder(Brent, Bisection)` - only a `NonConvergenceException` from Brent hands over to bisection, so a missing bracket still raises `NoBracketException`. Maturities past the last quote tenor are rejected by `CdsPricer.mtm` (`IllegalArgumentException`) rather than priced on the flat-extrapolated bucket; `jtd` and both CS01 measures go through `mtm` and inherit the check.

A 5Y position has exactly zero CS01 in the 7Y and 10Y buckets because lambda 4 and lambda 5 live on (5, 7] and (7, 10]; changing them cannot move a survival probability at or below 5Y.

`mvnw -q -pl crl-core test` exits 0 with 31 tests, 0 failures.
