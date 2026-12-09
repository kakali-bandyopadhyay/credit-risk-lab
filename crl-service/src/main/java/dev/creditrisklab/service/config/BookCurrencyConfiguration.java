package dev.creditrisklab.service.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class BookCurrencyConfiguration {
    @Bean
    BookCurrency bookCurrency(@Value("${crl.book.currency:USD}") String currency) {
        return new BookCurrency(currency);
    }
}
