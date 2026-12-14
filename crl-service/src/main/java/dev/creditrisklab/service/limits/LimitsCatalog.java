package dev.creditrisklab.service.limits;

import java.io.InputStream;
import java.util.Map;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;
import tools.jackson.dataformat.yaml.YAMLMapper;

@Component
public class LimitsCatalog implements InitializingBean {
    private final Resource resource;
    private volatile LimitsFile file;
    public LimitsCatalog(ResourceLoader loader, @Value("${crl.limits.file:classpath:limits/limits.yaml}") String location) {
        this.resource = loader.getResource(location);
    }
    @Override public void afterPropertiesSet() throws Exception {
        try (InputStream in = resource.getInputStream()) { file = YAMLMapper.builder().build().readValue(in, LimitsFile.class); }
        if (file == null || file.version() == null || file.books() == null || file.books().isEmpty())
            throw new IllegalStateException("limits file must define version and books");
        file.books().forEach((book, l) -> {
            if (book == null || book.isBlank() || l == null || java.util.Arrays.stream(l.values()).anyMatch(v -> v == null || !Double.isFinite(v) || v < 0))
                throw new IllegalStateException("limits must be present, numeric and non-negative for " + book);
        });
    }
    public String version() { return file.version(); }
    public LimitValues forBook(String book) { return file.books().get(book); }
    public record LimitsFile(String version, Map<String, LimitValues> books) {}
    public record LimitValues(Double var_limit, Double es_limit, Double hy_cs01_limit, Double ig_cs01_limit, Double jtd_single_name_limit) {
        public Double[] values() { return new Double[]{var_limit, es_limit, hy_cs01_limit, ig_cs01_limit, jtd_single_name_limit}; }
    }
}
