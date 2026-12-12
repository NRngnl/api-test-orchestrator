package io.vtz.apitest.infrastructure.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.moandjiezana.toml.Toml;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class FrameworkConfigLoader {
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
    private static final ObjectMapper JSON_MAPPER = new ObjectMapper();
    private static final ObjectMapper YAML_MAPPER = new ObjectMapper(new YAMLFactory());
    private static final int MAX_CACHE_ENTRIES = 64;
    private static final ConcurrentHashMap<FileCacheKey, ConfigTemplate> TEMPLATE_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ConfigCacheKey, FrameworkConfig> CONFIG_CACHE = new ConcurrentHashMap<>();

    private final Map<String, String> explicitVariables;

    public FrameworkConfigLoader() {
        this.explicitVariables = null;
    }

    public FrameworkConfigLoader(Map<String, String> variables) {
        this.explicitVariables = Map.copyOf(variables == null ? Map.of() : variables);
    }

    public FrameworkConfig load(Path path) {
        if (path == null) {
            return new FrameworkConfig();
        }
        if (!Files.exists(path)) {
            throw new IllegalArgumentException("Config file does not exist: " + path);
        }
        try {
            Path normalized = path.toAbsolutePath().normalize();
            BasicFileAttributes attributes = Files.readAttributes(normalized, BasicFileAttributes.class);
            FileCacheKey fileKey = new FileCacheKey(
                    normalized, attributes.lastModifiedTime(), attributes.size(), attributes.fileKey());
            ConfigTemplate template = loadTemplate(fileKey, normalized, path);
            List<String> resolvedValues = resolveVariables(template.variableNames());
            ConfigCacheKey configKey = new ConfigCacheKey(fileKey, resolvedValues);
            FrameworkConfig snapshot = CONFIG_CACHE.get(configKey);
            if (snapshot == null) {
                String content = template.variableNames().isEmpty()
                        ? template.content()
                        : substituteVariables(template.content(), template.variableNames(), resolvedValues);
                snapshot = parse(content, template.format());
                putBounded(CONFIG_CACHE, configKey, snapshot);
            }
            return copyOf(snapshot);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load config: " + path, e);
        }
    }

    private static ConfigTemplate loadTemplate(FileCacheKey fileKey, Path normalized, Path originalPath) throws IOException {
        ConfigTemplate cached = TEMPLATE_CACHE.get(fileKey);
        if (cached != null) {
            return cached;
        }
        ConfigFormat format = detectFormat(normalized, originalPath);
        String content = Files.readString(normalized);
        List<String> variableNames = extractVariableNames(content);
        ConfigTemplate template = new ConfigTemplate(content, variableNames, format);
        putBounded(TEMPLATE_CACHE, fileKey, template);
        return template;
    }

    private static ConfigFormat detectFormat(Path normalized, Path originalPath) {
        String fileName = normalized.getFileName().toString().toLowerCase(Locale.ROOT);
        if (fileName.endsWith(".yml") || fileName.endsWith(".yaml")) {
            return ConfigFormat.YAML;
        }
        if (fileName.endsWith(".json")) {
            return ConfigFormat.JSON;
        }
        if (fileName.endsWith(".toml")) {
            return ConfigFormat.TOML;
        }
        throw new IllegalArgumentException("Unsupported config file format: " + originalPath);
    }

    private static List<String> extractVariableNames(String content) {
        if (content.indexOf("${") < 0) {
            return List.of();
        }
        Matcher matcher = VARIABLE.matcher(content);
        Set<String> names = new LinkedHashSet<>();
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names.isEmpty() ? List.of() : List.copyOf(names);
    }

    private List<String> resolveVariables(List<String> variableNames) {
        if (variableNames.isEmpty()) {
            return List.of();
        }
        List<String> values = new ArrayList<>(variableNames.size());
        for (String name : variableNames) {
            String value = lookupVariable(name);
            if (value == null) {
                throw new IllegalArgumentException("Missing config variable: " + name);
            }
            values.add(value);
        }
        return List.copyOf(values);
    }

    private String lookupVariable(String key) {
        if (explicitVariables != null) {
            return explicitVariables.get(key);
        }
        Object property = System.getProperties().get(key);
        if (property != null) {
            return String.valueOf(property);
        }
        return System.getenv(key);
    }

    private static String substituteVariables(
            String content, List<String> variableNames, List<String> resolvedValues) {
        Map<String, String> valuesByName = new LinkedHashMap<>(variableNames.size());
        for (int i = 0; i < variableNames.size(); i++) {
            valuesByName.put(variableNames.get(i), resolvedValues.get(i));
        }
        Matcher matcher = VARIABLE.matcher(content);
        StringBuilder builder = new StringBuilder(content.length());
        while (matcher.find()) {
            String value = valuesByName.get(matcher.group(1));
            matcher.appendReplacement(builder, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(builder);
        return builder.toString();
    }

    private static FrameworkConfig parse(String content, ConfigFormat format) throws IOException {
        return switch (format) {
            case YAML -> YAML_MAPPER.readValue(content, FrameworkConfig.class);
            case JSON -> JSON_MAPPER.readValue(content, FrameworkConfig.class);
            case TOML -> new Toml().read(content).to(FrameworkConfig.class);
        };
    }

    private static <K, V> void putBounded(ConcurrentHashMap<K, V> cache, K key, V value) {
        if (cache.size() >= MAX_CACHE_ENTRIES) {
            cache.clear();
        }
        cache.put(key, value);
    }

    private static FrameworkConfig copyOf(FrameworkConfig source) {
        if (source == null) {
            return null;
        }
        FrameworkConfig copy = new FrameworkConfig();
        copy.api = copyApi(source.api);
        copy.apps = copyApps(source.apps);
        copy.karate = copyKarate(source.karate);
        copy.database = copyDatabase(source.database);
        copy.mysql = copyMysql(source.mysql);
        copy.databases = copyDatabases(source.databases);
        copy.logging = copyLogging(source.logging);
        return copy;
    }

    private static FrameworkConfig.Api copyApi(FrameworkConfig.Api source) {
        if (source == null) {
            return null;
        }
        FrameworkConfig.Api copy = new FrameworkConfig.Api();
        copy.command = copyList(source.command);
        copy.workingDir = source.workingDir;
        copy.healthUrl = source.healthUrl;
        copy.healthTimeoutSeconds = source.healthTimeoutSeconds;
        copy.healthIntervalMillis = source.healthIntervalMillis;
        copy.stopGraceSeconds = source.stopGraceSeconds;
        copy.environment = copyMap(source.environment);
        copy.dbEnv = copyMap(source.dbEnv);
        copy.replicaEnv = copyMap(source.replicaEnv);
        return copy;
    }

    private static Map<String, FrameworkConfig.App> copyApps(Map<String, FrameworkConfig.App> source) {
        if (source == null) {
            return null;
        }
        Map<String, FrameworkConfig.App> copy = new LinkedHashMap<>(source.size());
        source.forEach((name, app) -> copy.put(name, copyApp(app)));
        return copy;
    }

    private static FrameworkConfig.App copyApp(FrameworkConfig.App source) {
        if (source == null) {
            return null;
        }
        FrameworkConfig.App copy = new FrameworkConfig.App();
        copy.command = copyList(source.command);
        copy.workingDir = source.workingDir;
        copy.envFile = source.envFile;
        copy.environment = copyMap(source.environment);
        copy.dbEnv = copyMap(source.dbEnv);
        copy.replicaEnv = copyMap(source.replicaEnv);
        copy.baseUrl = source.baseUrl;
        copy.healthPath = source.healthPath;
        copy.healthTimeout = source.healthTimeout;
        copy.healthIntervalMillis = source.healthIntervalMillis;
        copy.stopGraceSeconds = source.stopGraceSeconds;
        copy.dependsOn = copyList(source.dependsOn);
        return copy;
    }

    private static FrameworkConfig.Karate copyKarate(FrameworkConfig.Karate source) {
        if (source == null) {
            return null;
        }
        FrameworkConfig.Karate copy = new FrameworkConfig.Karate();
        copy.workingDir = source.workingDir;
        copy.configDir = source.configDir;
        copy.outputDir = source.outputDir;
        copy.threads = source.threads;
        copy.mockPorts = copyList(source.mockPorts);
        copy.mockStopMode = source.mockStopMode;
        copy.mockKeepAlive = source.mockKeepAlive;
        copy.outputHtml = source.outputHtml;
        copy.outputJsonLines = source.outputJsonLines;
        copy.outputCucumberJson = source.outputCucumberJson;
        copy.outputJunitXml = source.outputJunitXml;
        copy.backupReportDir = source.backupReportDir;
        copy.captureStepLogs = source.captureStepLogs;
        copy.consoleLevel = source.consoleLevel;
        copy.defaultPaths = copyList(source.defaultPaths);
        copy.tags = copyList(source.tags);
        copy.systemProperties = copyMap(source.systemProperties);
        return copy;
    }

    private static FrameworkConfig.Database copyDatabase(FrameworkConfig.Database source) {
        if (source == null) {
            return null;
        }
        FrameworkConfig.Database copy = new FrameworkConfig.Database();
        copyDatabaseSettingsFields(source, copy);
        copy.defaultName = source.defaultName;
        if (source.targets == null) {
            copy.targets = null;
        } else {
            Map<String, FrameworkConfig.DatabaseSettings> targets = new LinkedHashMap<>(source.targets.size());
            source.targets.forEach((name, settings) -> targets.put(name, copyDatabaseSettings(settings)));
            copy.targets = targets;
        }
        return copy;
    }

    private static FrameworkConfig.DatabaseSettings copyDatabaseSettings(FrameworkConfig.DatabaseSettings source) {
        if (source == null) {
            return null;
        }
        FrameworkConfig.DatabaseSettings copy = new FrameworkConfig.DatabaseSettings();
        copyDatabaseSettingsFields(source, copy);
        return copy;
    }

    private static void copyDatabaseSettingsFields(
            FrameworkConfig.DatabaseSettings source, FrameworkConfig.DatabaseSettings target) {
        target.jdbcUrl = source.jdbcUrl;
        target.username = source.username;
        target.password = source.password;
        target.defaults = copyObjectMap(source.defaults);
        if (source.tableDefaults == null) {
            target.tableDefaults = null;
        } else {
            Map<String, Map<String, Object>> tableDefaults = new LinkedHashMap<>(source.tableDefaults.size());
            source.tableDefaults.forEach((table, row) -> tableDefaults.put(table, copyObjectMap(row)));
            target.tableDefaults = tableDefaults;
        }
        if (source.generatedColumns == null) {
            target.generatedColumns = null;
        } else {
            Map<String, FrameworkConfig.GeneratedColumn> generated = new LinkedHashMap<>(source.generatedColumns.size());
            source.generatedColumns.forEach((column, config) -> generated.put(column, copyGeneratedColumn(config)));
            target.generatedColumns = generated;
        }
    }

    private static FrameworkConfig.GeneratedColumn copyGeneratedColumn(FrameworkConfig.GeneratedColumn source) {
        if (source == null) {
            return null;
        }
        FrameworkConfig.GeneratedColumn copy = new FrameworkConfig.GeneratedColumn();
        copy.tables = source.tables == null ? null : new LinkedHashSet<>(source.tables);
        copy.length = source.length;
        return copy;
    }

    private static WorkerDatabaseSettings.Mysql copyMysql(WorkerDatabaseSettings.Mysql source) {
        if (source == null) {
            return null;
        }
        WorkerDatabaseSettings.Mysql copy = new WorkerDatabaseSettings.Mysql();
        copy.jdbcUrl = source.jdbcUrl;
        copy.replicaJdbcUrl = source.replicaJdbcUrl;
        copy.username = source.username;
        copy.password = source.password;
        copy.replicaToPrimary = source.replicaToPrimary;
        return copy;
    }

    private static Map<String, WorkerDatabaseSettings.Source> copyDatabases(
            Map<String, WorkerDatabaseSettings.Source> source) {
        if (source == null) {
            return null;
        }
        Map<String, WorkerDatabaseSettings.Source> copy = new LinkedHashMap<>(source.size());
        source.forEach((name, entry) -> copy.put(name, copySource(entry)));
        return copy;
    }

    private static WorkerDatabaseSettings.Source copySource(WorkerDatabaseSettings.Source source) {
        if (source == null) {
            return null;
        }
        WorkerDatabaseSettings.Source copy = new WorkerDatabaseSettings.Source();
        copy.initSql = copyList(source.initSql);
        return copy;
    }

    private static FrameworkConfig.Logging copyLogging(FrameworkConfig.Logging source) {
        if (source == null) {
            return null;
        }
        FrameworkConfig.Logging copy = new FrameworkConfig.Logging();
        copy.level = source.level;
        copy.includePatterns = copyList(source.includePatterns);
        copy.excludePatterns = copyList(source.excludePatterns);
        copy.failedOnly = source.failedOnly;
        copy.sqlStats = source.sqlStats;
        copy.colors = source.colors;
        copy.jsonLogColors = copyMap(source.jsonLogColors);
        copy.jsonLogTypeColors = copyMap(source.jsonLogTypeColors);
        copy.jsonLogHighlightColors = copyMap(source.jsonLogHighlightColors);
        return copy;
    }

    private static <T> List<T> copyList(List<T> source) {
        return source == null ? null : new ArrayList<>(source);
    }

    private static <K, V> Map<K, V> copyMap(Map<K, V> source) {
        return source == null ? null : new LinkedHashMap<>(source);
    }

    private static Map<String, Object> copyObjectMap(Map<String, Object> source) {
        if (source == null) {
            return null;
        }
        Map<String, Object> copy = new LinkedHashMap<>(source.size());
        source.forEach((key, value) -> copy.put(key, copyValue(value)));
        return copy;
    }

    private static Object copyValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>(map.size());
            map.forEach((k, v) -> copy.put(k, copyValue(v)));
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(copyValue(item));
            }
            return copy;
        }
        if (value instanceof Set<?> set) {
            Set<Object> copy = new LinkedHashSet<>(set.size());
            for (Object item : set) {
                copy.add(copyValue(item));
            }
            return copy;
        }
        return value;
    }

    private enum ConfigFormat {
        YAML,
        JSON,
        TOML
    }

    private record FileCacheKey(Path path, FileTime lastModified, long size, Object fileKey) {
    }

    private record ConfigTemplate(String content, List<String> variableNames, ConfigFormat format) {
    }

    private record ConfigCacheKey(FileCacheKey fileKey, List<String> resolvedValues) {
    }
}
