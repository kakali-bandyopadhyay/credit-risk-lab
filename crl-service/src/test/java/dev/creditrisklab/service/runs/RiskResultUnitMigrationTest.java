package dev.creditrisklab.service.runs;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.flywaydb.core.Flyway;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class RiskResultUnitMigrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine")
            .withDatabaseName("credit_risk_lab").withUsername("test").withPassword("test");

    @Test
    void migrationBackfillsPersistedMeasureUnitsAndMakesThemRequired() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .placeholders(Map.of("bookCurrency", "USD")).target("2").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);
        String runId = "a".repeat(64);
        jdbc.update("INSERT INTO run(run_id,kind,canonical_input,model_version,status) VALUES (?, 'var', '{}'::jsonb, 'test', 'SUCCEEDED')", runId);
        jdbc.update("INSERT INTO risk_result(run_id,attempt,position_id,measure,bucket,value) VALUES (?,1,'BOOK','VAR_99','ALL',123)", runId);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .placeholders(Map.of("bookCurrency", "USD")).load().migrate();

        assertThat(jdbc.queryForObject("SELECT unit FROM risk_result WHERE run_id=?", String.class, runId)).isEqualTo("USD");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM risk_result WHERE unit IS NULL", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns WHERE table_name='risk_result' AND column_name='unit'", String.class)).isEqualTo("NO");
    }
}
