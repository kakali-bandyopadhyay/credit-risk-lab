package dev.creditrisklab.service.limits;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

class LimitsCatalogTest {
    @Test void loadsSyntheticLimitsFromJacksonYaml() throws Exception {
        var catalog=new LimitsCatalog(new DefaultResourceLoader(),"classpath:limits/limits.yaml");
        catalog.afterPropertiesSet();
        assertThat(catalog.version()).isEqualTo("limits-v0.2-synthetic");
        assertThat(catalog.forBook("SYNTHETIC-CDS").ig_cs01_limit()).isEqualTo(795000.0);
        assertThat(catalog.forBook("SYNTHETIC-CDS").jtd_single_name_limit()).isEqualTo(75000000.0);
    }
    @Test void rejectsMissingAndNegativeLimits() throws Exception {
        var missing=Files.createTempFile("limits-missing",".yaml");
        Files.writeString(missing,"version: bad\nbooks:\n  TEST:\n    var_limit: 10\n");
        var catalog=new LimitsCatalog(new DefaultResourceLoader(),missing.toUri().toString());
        assertThatThrownBy(catalog::afterPropertiesSet).isInstanceOf(Exception.class);
        var negative=Files.createTempFile("limits-negative",".yaml");
        Files.writeString(negative,"version: bad\nbooks:\n  TEST:\n    var_limit: -1\n    es_limit: 0\n    hy_cs01_limit: 0\n    ig_cs01_limit: 0\n    jtd_single_name_limit: 0\n");
        var invalid=new LimitsCatalog(new DefaultResourceLoader(),negative.toUri().toString());
        assertThatThrownBy(invalid::afterPropertiesSet).isInstanceOf(IllegalStateException.class);
    }
}
