package dev.creditrisklab.service;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.info.Info;

@SpringBootApplication
@OpenAPIDefinition(info = @Info(title = "credit-risk-lab API", version = "0.1.0"))
public class CreditRiskLabApplication {
    public static void main(String[] args) {
        SpringApplication.run(CreditRiskLabApplication.class, args);
    }

}
