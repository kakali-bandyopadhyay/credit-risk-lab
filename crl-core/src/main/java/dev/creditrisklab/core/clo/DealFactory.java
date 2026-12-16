package dev.creditrisklab.core.clo;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Loads deal and scenario YAML using SnakeYAML's safe constructor. */
public final class DealFactory {
    private DealFactory() { }

    public static Deal fromYaml(Path path) {
        try (InputStream in = Files.newInputStream(path)) {
            return fromYaml(in);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read deal YAML " + path, e);
        }
    }

    public static Deal fromYaml(InputStream in) {
        Map<?, ?> root = root(in, "deal");
        List<?> rawNotes = list(root, "notes");
        List<?> rawPool = list(root, "pool");
        List<NoteClass> notes = new ArrayList<>();
        for (int i = 0; i < rawNotes.size(); i++) {
            String prefix = "notes[" + i + "]";
            Map<?, ?> n = object(rawNotes.get(i), prefix);
            Double oc = optionalNumber(n, "ocTrigger", prefix);
            Double ic = optionalNumber(n, "icTrigger", prefix);
            notes.add(new NoteClass(string(n, "name", prefix), money(n, "par", prefix),
                    number(n, "spread", prefix), oc, ic));
        }
        List<Loan> pool = new ArrayList<>();
        for (int i = 0; i < rawPool.size(); i++) {
            String prefix = "pool[" + i + "]";
            Map<?, ?> l = object(rawPool.get(i), prefix);
            pool.add(new Loan(string(l, "id", prefix), money(l, "par", prefix),
                    string(l, "rating", prefix), number(l, "spread", prefix),
                    integer(l, "maturityQuarter", prefix)));
        }
        return new Deal(string(root, "name", "deal"), number(root, "rate3m", "deal"),
                number(root, "seniorFeeRate", "deal"), number(root, "cccLimit", "deal"),
                number(root, "cccPrice", "deal"), pool, notes, money(root, "equityPar", "deal"));
    }

    public static Map<String, Scenario> scenariosFromYaml(InputStream in) {
        Map<?, ?> root = root(in, "scenarios");
        Map<String, Scenario> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : root.entrySet()) {
            if (!(entry.getKey() instanceof String name)) {
                throw new IllegalArgumentException("scenario name must be text");
            }
            Map<?, ?> fields = object(entry.getValue(), name);
            double cdr = number(fields, "cdr", name);
            double cpr = number(fields, "cpr", name);
            double recovery = number(fields, "recovery", name);
            result.put(name, new Scenario(name, new CdrDefaults(cdr), cpr, recovery));
        }
        return Map.copyOf(result);
    }

    private static Map<?, ?> root(InputStream in, String description) {
        if (in == null) throw new IllegalArgumentException(description + " YAML input is required");
        Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
        return object(loaded, description);
    }

    private static Map<?, ?> object(Object value, String path) {
        if (!(value instanceof Map<?, ?> map)) throw new IllegalArgumentException(path + " must be a mapping");
        return map;
    }

    private static List<?> list(Map<?, ?> map, String field) {
        Object value = map.get(field);
        if (!(value instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException(field + " must be a non-empty list");
        }
        return list;
    }

    private static Object required(Map<?, ?> map, String field, String prefix) {
        Object value = map.get(field);
        if (value == null) throw new IllegalArgumentException(prefix + "." + field + " is required");
        return value;
    }

    private static String string(Map<?, ?> map, String field, String prefix) {
        Object value = required(map, field, prefix);
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException(prefix + "." + field + " must be non-blank text");
        }
        return s;
    }

    private static java.math.BigDecimal money(Map<?, ?> map, String field, String prefix) {
        Object value = required(map, field, prefix);
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException(prefix + "." + field + " must be a quoted decimal string");
        }
        try {
            return new java.math.BigDecimal(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(prefix + "." + field + " must be a decimal string", e);
        }
    }

    private static double number(Map<?, ?> map, String field, String prefix) {
        Object value = required(map, field, prefix);
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue())) {
            throw new IllegalArgumentException(prefix + "." + field + " must be a finite number");
        }
        return n.doubleValue();
    }

    private static Double optionalNumber(Map<?, ?> map, String field, String prefix) {
        Object value = map.get(field);
        if (value == null) return null;
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue())) {
            throw new IllegalArgumentException(prefix + "." + field + " must be a finite number");
        }
        return n.doubleValue();
    }

    private static int integer(Map<?, ?> map, String field, String prefix) {
        double value = number(map, field, prefix);
        if (value != Math.rint(value) || value > Integer.MAX_VALUE || value < Integer.MIN_VALUE) {
            throw new IllegalArgumentException(prefix + "." + field + " must be an integer");
        }
        return (int) value;
    }
}
