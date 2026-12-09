"""Independent VaR/ES and Kupiec cross-check computed from scenario losses alone."""

from __future__ import annotations

import argparse
import csv
import json
import math
from pathlib import Path

from scipy.stats import chi2


def tail_count(n: int, alpha: float) -> int:
    if n < 1 or not 0 < alpha < 1:
        raise ValueError("n must be positive and alpha must be in (0, 1)")
    # Decimal string arithmetic avoids 500 * (1 - .99) becoming 5.000000000000001.
    from decimal import Decimal, ROUND_CEILING

    return int((Decimal(n) * (Decimal(1) - Decimal(str(alpha)))).to_integral_value(rounding=ROUND_CEILING))


def value_at_risk(losses: list[float], alpha: float) -> float:
    ordered = sorted(losses, reverse=True)
    return ordered[tail_count(len(ordered), alpha) - 1]


def expected_shortfall(losses: list[float], alpha: float) -> float:
    ordered = sorted(losses, reverse=True)
    k = tail_count(len(ordered), alpha)
    return math.fsum(ordered[:k]) / k


def kupiec_lr(exceptions: int, observations: int, probability: float = 0.01) -> float:
    if observations < 1 or not 0 <= exceptions <= observations or not 0 < probability < 1:
        raise ValueError("invalid Kupiec inputs")
    x, t = exceptions, observations
    q = x / t
    null = (t - x) * math.log1p(-probability) + x * math.log(probability)
    alt = (t - x) * (math.log1p(-q) if q < 1 else 0.0) + (x * math.log(q) if q > 0 else 0.0)
    return max(0.0, -2.0 * (null - alt))


def crosscheck(losses: list[float], window: int = 500, backtest_days: int = 250) -> dict[str, float | int]:
    if len(losses) < window + backtest_days:
        raise ValueError(f"insufficient losses: found {len(losses)}, need {window + backtest_days}")
    if not all(math.isfinite(loss) for loss in losses):
        raise ValueError("losses must be finite")
    portfolio_window = losses[-(window + backtest_days) : -backtest_days or None]
    exceptions = 0
    for offset in range(backtest_days):
        end = len(losses) - backtest_days + offset
        threshold = value_at_risk(losses[end - window : end], 0.99)
        if losses[end] > threshold:  # Strict exception comparison, independent of Java output.
            exceptions += 1
    lr = kupiec_lr(exceptions, backtest_days)
    return {
        "VaR_99": value_at_risk(portfolio_window, 0.99),
        "ES_975": expected_shortfall(portfolio_window, 0.975),
        "ES_99": expected_shortfall(portfolio_window, 0.99),
        "exceptions": exceptions,
        "LR": lr,
        "p_value": float(chi2.sf(lr, 1)),
    }


def read_losses(path: Path) -> list[float]:
    with path.open(newline="", encoding="utf-8") as stream:
        rows = sorted(csv.DictReader(stream), key=lambda row: row["date"])
    return [float(row["loss"]) for row in rows]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("losses", type=Path)
    parser.add_argument("expected", type=Path)
    args = parser.parse_args()
    result = crosscheck(read_losses(args.losses))
    expected = json.loads(args.expected.read_text(encoding="utf-8"))
    for key, actual in result.items():
        if abs(actual - expected[key]) > 1e-8:
            raise SystemExit(f"{key} differs: Python={actual}, Java={expected[key]}")
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    main()
