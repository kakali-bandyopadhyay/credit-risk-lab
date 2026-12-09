package dev.creditrisklab.service.config;

/** Configured ISO 4217 currency for all book-denominated values. */
public record BookCurrency(String code) {
    public BookCurrency {
        if (code == null || !code.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("crl.book.currency must be a three-letter uppercase ISO currency code");
        }
        try {
            java.util.Currency.getInstance(code);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("crl.book.currency must be a valid ISO 4217 currency code", ex);
        }
    }

    public String perBasisPoint() { return code + "/bp"; }
}
