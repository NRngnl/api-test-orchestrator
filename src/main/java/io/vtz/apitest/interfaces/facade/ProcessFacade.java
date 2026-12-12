package io.vtz.apitest.interfaces.facade;

import io.vtz.apitest.application.port.CommandRunnerPort;
import io.vtz.apitest.application.service.DotenvParser;
import io.vtz.apitest.domain.process.CommandResult;
import io.vtz.apitest.domain.process.ExecCommandSpec;
import io.vtz.apitest.interfaces.cli.ApiLogFormatter;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;

public class ProcessFacade {
    private static final String DEFAULT_LOG_PREFIX = "[batch] ";

    private final CommandRunnerPort commandRunner;
    private final DotenvParser dotenvParser;
    private final ApiLogFormatter logFormatter;
    private final Function<UnaryOperator<String>, Map<String, String>> databaseEnv;

    public ProcessFacade(
            CommandRunnerPort commandRunner,
            DotenvParser dotenvParser,
            ApiLogFormatter logFormatter,
            Function<UnaryOperator<String>, Map<String, String>> databaseEnv) {
        this.commandRunner = commandRunner;
        this.dotenvParser = dotenvParser;
        this.logFormatter = logFormatter;
        this.databaseEnv = databaseEnv;
    }

    public CommandResult execCmd(Map<String, Object> options) {
        if (options == null) {
            throw new IllegalArgumentException("execCmd requires options");
        }
        List<String> command = toStringList(options.get("args"));
        String envFile = string(options.get("envFile"));
        Map<String, String> envDefaults = envFile != null && !envFile.isBlank()
                ? dotenvParser.parse(Path.of(envFile))
                : Map.of();
        Map<String, String> explicitEnv = toStringMap(options.get("env"));
        UnaryOperator<String> effective = key -> {
            String value = explicitEnv.get(key);
            if (value == null) {
                value = System.getenv(key);
            }
            return value == null ? envDefaults.get(key) : value;
        };
        Map<String, String> dbEnv = databaseEnv.apply(effective);
        Map<String, String> envOverrides = mergeEnvOverrides(dbEnv, explicitEnv);
        String configuredLogPrefix = string(options.get("logPrefix"));
        String logPrefix = configuredLogPrefix == null ? DEFAULT_LOG_PREFIX : configuredLogPrefix;
        Duration timeout = timeout(options.get("timeoutSeconds"));
        ExecCommandSpec spec = new ExecCommandSpec(command, null, envDefaults, envOverrides, timeout);
        return commandRunner.run(spec, event -> System.out.println(logFormatter.line(logPrefix, event)));
    }

    private static Map<String, String> mergeEnvOverrides(
            Map<String, String> dbEnv,
            Map<String, String> explicitEnv) {
        if (dbEnv == null || dbEnv.isEmpty()) {
            return explicitEnv;
        }
        if (explicitEnv.isEmpty()) {
            return dbEnv;
        }
        Map<String, String> merged = LinkedHashMap.newLinkedHashMap(dbEnv.size() + explicitEnv.size());
        merged.putAll(dbEnv);
        merged.putAll(explicitEnv);
        return merged;
    }

    private static List<String> toStringList(Object value) {
        List<String> command;
        if (value instanceof List<?> list) {
            command = stringifyItems(list, list.size());
        } else if (value instanceof Object[] array) {
            command = stringifyItems(Arrays.asList(array), array.length);
        } else if (value instanceof Iterable<?> iterable) {
            command = stringifyItems(iterable, 8);
        } else {
            throw new IllegalArgumentException("execCmd requires 'args' as a non-empty list");
        }
        if (command.isEmpty() || command.getFirst().isBlank()) {
            throw new IllegalArgumentException("execCmd requires 'args' as a non-empty command list");
        }
        return command;
    }

    private static List<String> stringifyItems(Iterable<?> values, int initialCapacity) {
        List<String> items = new ArrayList<>(initialCapacity);
        for (Object item : values) {
            if (item == null) {
                throw new IllegalArgumentException("execCmd 'args' entries must not be null");
            }
            items.add(String.valueOf(item));
        }
        return items;
    }

    private static Map<String, String> toStringMap(Object value) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("execCmd 'env' must be a map when provided");
        }
        if (map.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = LinkedHashMap.newLinkedHashMap(map.size());
        map.forEach((key, entryValue) -> {
            String envKey = key == null ? null : String.valueOf(key);
            if (envKey == null || envKey.isBlank()) {
                throw new IllegalArgumentException("execCmd 'env' keys must not be blank");
            }
            if (envKey.contains("=")) {
                throw new IllegalArgumentException("execCmd 'env' keys must not contain '='");
            }
            if (entryValue == null) {
                throw new IllegalArgumentException("execCmd 'env' values must not be null");
            }
            result.put(envKey, String.valueOf(entryValue));
        });
        return result;
    }

    private static Duration timeout(Object value) {
        if (value == null) {
            return ExecCommandSpec.DEFAULT_TIMEOUT;
        }
        if (value instanceof Duration duration) {
            return validateTimeoutDuration(duration);
        }
        long seconds = parseTimeoutSeconds(value);
        if (seconds <= 0) {
            throw new IllegalArgumentException("execCmd 'timeoutSeconds' must be positive");
        }
        return Duration.ofSeconds(seconds);
    }

    private static Duration validateTimeoutDuration(Duration duration) {
        if (duration.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException("execCmd 'timeoutSeconds' must be at least 1 millisecond");
        }
        return duration;
    }

    private static long parseTimeoutSeconds(Object value) {
        try {
            BigDecimal seconds = switch (value) {
                case BigDecimal decimal -> decimal;
                case BigInteger integer -> new BigDecimal(integer);
                case Number number -> new BigDecimal(number.toString());
                default -> new BigDecimal(String.valueOf(value).trim());
            };
            return seconds.toBigIntegerExact().longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException("execCmd 'timeoutSeconds' must be a whole positive number", e);
        }
    }

    private static String string(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}
