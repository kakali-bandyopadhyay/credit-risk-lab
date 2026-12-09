package dev.creditrisklab.service;

import dev.creditrisklab.service.config.BookCurrencyConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class BookCurrencyConfigurationTest {
    @Test
    void rejectsCurrencyThatIsNotIso4217() {
        new ApplicationContextRunner()
                .withUserConfiguration(BookCurrencyConfiguration.class)
                .withPropertyValues("crl.book.currency=USX")
                .run(context -> assertThat(context).hasFailed());
    }
}
