package io.vtz.apitest.domain.db;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public record DatabaseNames(List<String> logical, Integer worker) {
    public static final DatabaseNames NONE = new DatabaseNames(List.of(), null);
    public static final String META_DATABASE = "ato_meta";
    public static final Pattern WORKER_DATABASE = Pattern.compile(".+_w[0-9]+");

    private static final Pattern LOGICAL_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,51}");
    private static final Pattern RESERVED_SUFFIX = Pattern.compile(".*_(w[0-9]+|tpl)");
    private static final Pattern JDBC_SCHEMA = Pattern.compile("^(jdbc:[^/]+//[^/?]*/)([^/?#]+)(.*)$");

    public DatabaseNames {
        logical = List.copyOf(logical);
        logical.forEach(DatabaseNames::requireLogicalName);
        if (worker != null && worker < 0) {
            throw new IllegalArgumentException("worker must not be negative: " + worker);
        }
    }

    public static void requireLogicalName(String name) {
        if (name == null || !LOGICAL_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "Logical database name must match [A-Za-z_][A-Za-z0-9_]{0,51}: " + name);
        }
        if (RESERVED_SUFFIX.matcher(name).matches() || META_DATABASE.equals(name)) {
            throw new IllegalArgumentException(
                    "Logical database name is reserved for worker or template databases: " + name);
        }
    }

    public boolean perWorker() {
        return worker != null && !logical.isEmpty();
    }

    public String physical(String name) {
        return perWorker() && logical.contains(name) ? name + "_w" + worker : name;
    }

    public String template(String name) {
        return name + "_tpl";
    }

    public Map<String, String> templateByLogical() {
        Map<String, String> names = new LinkedHashMap<>();
        logical.forEach(name -> names.put(name, template(name)));
        return Map.copyOf(names);
    }

    public Map<String, String> physicalByTemplate() {
        Map<String, String> names = new LinkedHashMap<>();
        logical.forEach(name -> names.put(template(name), physical(name)));
        return Map.copyOf(names);
    }

    public Map<String, String> physicalByLogical() {
        Map<String, String> names = new LinkedHashMap<>();
        logical.forEach(name -> names.put(name, physical(name)));
        return Map.copyOf(names);
    }

    public List<String> workerDatabases() {
        requireWorker();
        List<String> names = new ArrayList<>();
        logical.forEach(name -> names.add(physical(name)));
        return List.copyOf(names);
    }

    public void requireWorker() {
        if (worker == null) {
            throw new IllegalStateException("A worker number is required");
        }
    }

    public String physicalJdbcUrl(String jdbcUrl) {
        if (jdbcUrl == null) {
            return null;
        }
        Matcher matcher = JDBC_SCHEMA.matcher(jdbcUrl);
        if (!matcher.matches() || !logical.contains(matcher.group(2))) {
            return jdbcUrl;
        }
        return matcher.group(1) + physical(matcher.group(2)) + matcher.group(3);
    }
}
