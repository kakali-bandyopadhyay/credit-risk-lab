# Limits and breach checks

These are synthetic limits for a personal demo book – not a real risk appetite. They are configured in `crl-service/src/main/resources/limits/limits.yaml`.

## SYNTHETIC-CDS — 2026-12-03

| Measure | Measured | Limit | Measurement |
| --- | ---: | ---: | --- |
| VAR_99 | 1,316,082.01716281 USD | 1,400,000 USD | Loss |
| ES_975 | 1,397,153.15939559 USD | 1,750,000 USD | Loss |
| IG_CS01 | 635,286.8865665677 USD/bp | 795,000 USD/bp | Signed sum of tenor-bucketed CS01 |
| HY_CS01 | -146,240.5147770123 USD/bp | 45,000 USD/bp | Signed sum; compare absolute value |
| JTD_SINGLE_NAME | See limit check response by name | 75,000,000 USD | Loss on default, negative of per-name sum of pricer JTD |

| JTD single-name limit | Breaching names on 2026-12-03 |
| ---: | ---: |
| 6,000,000 USD | 50 |
| 25,000,000 USD | 42 |
| 50,000,000 USD | 28 |
| 75,000,000 USD | 4 |

The IG limit is `ceil(1.25 × abs(635286.8865665677) / 1000) × 1000 = 795000 USD/bp`. Group membership follows the engine's AA/A/BBB and BB/B/CCC buckets. VaR and ES use the stored successful `var` run for the requested date and book (default run inputs: window 500, backtestDays 250); a check never starts a run.

Until 16 Dec 2026 the reported VaR window omitted the latest 250 scenario days; the corrected VaR is below the limit. The book now has 5 breaches: HY_CS01 and 4 JTD names.

A breach occurs only when the measured value is greater than its limit. CS01 is compared by absolute value, with the signed value still returned. Equal-to-limit is OK. Excess is returned only for breaches. Breach ids are `br_` plus the first 20 lowercase hex characters of SHA-256 over UTF-8 `asOf|book|limitsVersion|measure|name`; `name` is BOOK for VaR/ES, IG/HY for CS01, and security id for JTD.

VaR, CS01 and JTD drivers are available. ES drivers are not computed in this version. Stress-P&L limits are not part of this version because the contract defines none.

The JTD single-name limit (75m) was set on 14 Dec 2026 after seeing the synthetic book's JTD distribution, so that the demo shows a handful of breaches rather than 50. The original illustrative 6m flagged every name where the book sells protection. Changing limits_version changes every breachId.
