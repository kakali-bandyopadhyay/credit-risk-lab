# K2 fixtures and rules

Files: `fixtures/K2_toy_deal.xlsx` (live formulas), `fixtures/k2_expected.csv` (578 rows exported from it), and `fixtures/toy_deal.yaml`. All data is synthetic.

## Cases

| Case | Inputs | What it proves |
| --- | --- | --- |
| T1 | L4 (5m, CCC) defaults in Q2; recovery 50% | B-test failure is cured by the exact amount, 408,163.27 USD |
| T2 | L2 (30m) defaults in Q2; recovery 50% | A-test failure blocks B and C interest; half-cent rounding |
| T3 | CDR 6%, CPR 10%; recovery 50% | Annual-to-quarterly rate conversion |

## Rules

1. Loans repay as a bullet in their maturity quarter.
2. T1 and T2 default one named loan in full; CDR cases default each loan at the quarterly rate.
3. The senior fee is charged on beginning-of-period performing par.
4. A coverage test passes at equality.
5. The OC cure uses the balance outstanding at that step. An IC failure diverts all remaining interest. Either is capped at the balance it repays.
6. Unpaid fees or interest are reported, not carried forward.
7. Every money cell is rounded to the cent, half to even.
8. Equity is bought at par; the annual IRR compounds the quarterly IRR.
9. Annual CDR and CPR convert as q = 1 - (1 - annual)^(1/4).

## Checks

- Cash in equals cash out in every quarter of every case.
- The workbook agrees with a separate Python calculation of the same rules on all 578 rows.
- `K2OracleTest` compares every row with the Java engine: money exactly, ratios within 1e-10, IRR within 1e-6.

An AI coding agent generated the workbook from a written build guide. The Java code, the workbook, and the Python check share the same rules, so agreement shows consistent implementation, not independent model validation.

Code patterns: Strategy (`DefaultModel`, `WaterfallStep`), Template Method (`WaterfallRunner`), and Factory (`DealFactory`).
