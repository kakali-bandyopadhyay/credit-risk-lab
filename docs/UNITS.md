# Response units

The S8a endpoints use the existing closed unit vocabulary. Every measured/limit/excess value is returned as `{ "value": number, "unit": code }`.

| Response fields | Unit |
| --- | --- |
| VaR, ES, JTD loss, JTD contributions, gross notional | USD (configured book currency) |
| IG/HY/net CS01, CS01 drivers | USD/bp (configured book currency per basis point) |
| Position count, pending count, ranks, audit id, step, token counts | count |

`latencyMs` is represented as a display string suffixed with `ms`; no new unit code is introduced. Status, measure, driver, and hash values are identifiers/text, not measured quantities.
