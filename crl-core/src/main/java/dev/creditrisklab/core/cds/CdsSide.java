package dev.creditrisklab.core.cds;

/**
 * Side of a CDS position, with the sign used by the P&amp;L and jump-to-default
 * conventions: a protection <em>buyer</em> is long credit risk (sign +1), a
 * <em>seller</em> is short (sign -1).
 */
public enum CdsSide {

    /** Protection buyer: pays the coupon, receives {@code N * (1 - R)} on default. */
    BUYER(1),

    /** Protection seller: receives the coupon, pays {@code N * (1 - R)} on default. */
    SELLER(-1);

    private final int sign;

    CdsSide(int sign) {
        this.sign = sign;
    }

    /** {@code +1} for a buyer, {@code -1} for a seller. */
    public int sign() {
        return sign;
    }
}
