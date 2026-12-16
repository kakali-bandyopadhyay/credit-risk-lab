package dev.creditrisklab.core.clo;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/** Projects loan-level interest, defaults, maturity bullets, prepayments, and recoveries. */
public final class CollateralEngine {
    public CollateralPeriod project(Deal deal, Scenario scenario, int quarter,
                                    Map<String, BigDecimal> loanParBop) {
        if (quarter < 1) throw new IllegalArgumentException("quarter must be at least 1");
        BigDecimal bop = Money.ZERO;
        BigDecimal defaults = Money.ZERO;
        BigDecimal interest = Money.ZERO;
        BigDecimal scheduled = Money.ZERO;
        BigDecimal prepay = Money.ZERO;
        BigDecimal recoveries = Money.ZERO;
        BigDecimal cccEop = Money.ZERO;
        Map<String, BigDecimal> eopByLoan = new LinkedHashMap<>();
        BigDecimal qCpr = Money.rate(Rates.quarterly(scenario.annualCpr()));
        BigDecimal recoveryRate = Money.rate(scenario.recovery());

        for (Loan loan : deal.pool()) {
            BigDecimal par = Money.round(loanParBop.getOrDefault(loan.id(), Money.ZERO));
            if (par.signum() < 0) throw new IllegalArgumentException("negative BOP par for " + loan.id());
            bop = bop.add(par);
            BigDecimal d = Money.round(scenario.defaults().defaults(loan, par, quarter));
            if (d.signum() < 0 || d.compareTo(par) > 0) {
                throw new IllegalStateException("defaults outside BOP par for " + loan.id());
            }
            BigDecimal surviving = par.subtract(d);
            BigDecimal coupon = Money.rate(loan.spread()).add(Money.rate(deal.rate3m()));
            BigDecimal loanInterest = Money.round(surviving.multiply(coupon).multiply(Money.QUARTER));
            BigDecimal loanScheduled = loan.maturityQuarter() == quarter ? surviving : Money.ZERO;
            BigDecimal loanPrepay = Money.round(surviving.subtract(loanScheduled).multiply(qCpr));
            BigDecimal loanEop = surviving.subtract(loanScheduled).subtract(loanPrepay);
            BigDecimal loanRecovery = Money.round(d.multiply(recoveryRate));

            defaults = defaults.add(d);
            interest = interest.add(loanInterest);
            scheduled = scheduled.add(loanScheduled);
            prepay = prepay.add(loanPrepay);
            recoveries = recoveries.add(loanRecovery);
            if (loan.isCcc()) cccEop = cccEop.add(loanEop);
            eopByLoan.put(loan.id(), Money.round(loanEop));
        }

        BigDecimal pp = Money.round(scheduled.add(prepay).add(recoveries));
        BigDecimal eop = Money.round(bop.subtract(defaults).subtract(scheduled).subtract(prepay));
        BigDecimal excess = cccEop.subtract(Money.rate(deal.cccLimit()).multiply(eop)).max(BigDecimal.ZERO);
        BigDecimal haircut = Money.round(excess.multiply(BigDecimal.ONE.subtract(Money.rate(deal.cccPrice()))));
        BigDecimal numerator = Money.round(eop.subtract(haircut).add(pp));
        return new CollateralPeriod(quarter, Money.round(bop), Money.round(defaults),
                Money.round(interest), Money.round(scheduled), Money.round(prepay),
                Money.round(recoveries), pp, eop, Money.round(cccEop), haircut, numerator,
                eopByLoan);
    }
}
