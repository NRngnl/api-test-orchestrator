package io.vtz.apitest.interfaces.facade;

import io.vtz.apitest.application.port.DatabasePort;
import io.vtz.apitest.application.service.ChecksumService;
import io.vtz.apitest.application.service.DateFactory;
import io.vtz.apitest.application.service.DotenvParser;
import io.vtz.apitest.application.service.FixtureRowPreparer;
import io.vtz.apitest.application.service.IdentifierFactory;
import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.db.DatabaseNames;
import io.vtz.apitest.domain.db.DatabaseTarget;
import io.vtz.apitest.infrastructure.config.FrameworkConfig;
import io.vtz.apitest.infrastructure.config.FrameworkConfigLoader;
import io.vtz.apitest.infrastructure.db.DatabaseGatewayRegistry;
import io.vtz.apitest.infrastructure.db.QualifierRewritingDatabase;
import io.vtz.apitest.infrastructure.karate.KarateMockServerRegistry;
import io.vtz.apitest.infrastructure.process.ProcessCommandRunner;
import io.vtz.apitest.interfaces.cli.ApiLogFormatter;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ApiTestOrchestrator implements AutoCloseable {
    public static final String CONFIG_PROPERTY = "ato.config";
    public static final String WORKER_PROPERTY = "ato.worker";
    private static final String CONFIG_ENVIRONMENT_VARIABLE = "ATO_CONFIG";
    private static final KarateMockServerRegistry PROCESS_MOCK_SERVERS = new KarateMockServerRegistry();
    private static final DatabaseGatewayRegistry PROCESS_DATABASE_GATEWAYS = new DatabaseGatewayRegistry();

    private final FrameworkConfig config;
    private final DatabaseNames databaseNames;
    private final Map<String, DatabaseFacade> databaseFacades;
    private final MockServerFacade mockServerFacade;
    private final DateFactory dateFactory;
    private final IdentifierFactory identifierFactory;
    private final ChecksumService checksumService;
    private final ProcessFacade processFacade;
    private final AppsFacade appsFacade;
    private final FeatureBridge featureBridge;

    public ApiTestOrchestrator(FrameworkConfig config) {
        this(config, workerFromProperty());
    }

    public ApiTestOrchestrator(FrameworkConfig config, Integer worker) {
        this.config = config;
        this.databaseNames = config.toDatabaseNames(worker);
        this.identifierFactory = new IdentifierFactory();
        this.databaseFacades = createDatabaseFacades(config, databaseNames, identifierFactory);
        this.mockServerFacade = new MockServerFacade(PROCESS_MOCK_SERVERS, config.toMockStopMode(), config.toMockKeepAlive());
        PROCESS_MOCK_SERVERS.reservePorts(config.karate.mockPorts);
        this.dateFactory = new DateFactory();
        this.checksumService = new ChecksumService();
        List<AppSpec> appSpecs = config.toAppSpecs();
        this.processFacade = new ProcessFacade(
                new ProcessCommandRunner(),
                new DotenvParser(),
                new ApiLogFormatter(config.logging),
                effective -> config.toChildDatabaseEnv(databaseNames, effective));
        this.appsFacade = new AppsFacade(() -> appSpecs);
        this.featureBridge = new FeatureBridge(
                databaseFacades,
                config.defaultDatabaseName(),
                mockServerFacade,
                dateFactory,
                identifierFactory,
                checksumService,
                processFacade);
    }

    public static void reserveProcessMockPorts(Collection<Integer> ports) {
        PROCESS_MOCK_SERVERS.reservePorts(ports);
    }

    public static void stopProcessMockServers() {
        PROCESS_MOCK_SERVERS.stopAll();
    }

    public static Integer workerFromProperty() {
        String value = System.getProperty(WORKER_PROPERTY);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(WORKER_PROPERTY + " must be a whole number: " + value, e);
        }
    }

    public static String configPathFromEnvironment() {
        String configPath = System.getProperty(CONFIG_PROPERTY);
        if (configPath == null || configPath.isBlank()) {
            configPath = System.getenv(CONFIG_ENVIRONMENT_VARIABLE);
        }
        return configPath == null || configPath.isBlank() ? null : configPath;
    }

    public static ApiTestOrchestrator fromEnvironment() {
        String configPath = configPathFromEnvironment();
        if (configPath != null) {
            return fromConfig(configPath);
        }
        FrameworkConfig config = new FrameworkConfig();
        String jdbcUrl = System.getenv("ATO_JDBC_URL");
        if (jdbcUrl != null && !jdbcUrl.isBlank()) {
            config.database.jdbcUrl = jdbcUrl;
            config.database.username = System.getenv("ATO_DB_USERNAME");
            config.database.password = System.getenv("ATO_DB_PASSWORD");
        }
        return new ApiTestOrchestrator(config);
    }

    public static ApiTestOrchestrator fromConfig(String path) {
        FrameworkConfig config = new FrameworkConfigLoader().load(Path.of(path));
        return new ApiTestOrchestrator(config);
    }

    public FrameworkConfig config() {
        return config;
    }

    public DatabaseFacade db() {
        DatabaseFacade databaseFacade = dbOrNull();
        if (databaseFacade == null) {
            throw new IllegalStateException("Database is not configured");
        }
        return databaseFacade;
    }

    public DatabaseFacade db(String name) {
        DatabaseFacade databaseFacade = databaseFacades.get(name);
        if (databaseFacade == null) {
            throw new IllegalArgumentException("Database is not configured: " + name);
        }
        return databaseFacade;
    }

    public Set<String> dbNames() {
        return databaseFacades.keySet();
    }

    public String dbName(String logicalName) {
        return databaseNames.physical(logicalName);
    }

    public MockServerFacade mocks() {
        return mockServerFacade;
    }

    public DateFactory date() {
        return dateFactory;
    }

    public IdentifierFactory ids() {
        return identifierFactory;
    }

    public ChecksumService checksum() {
        return checksumService;
    }

    public ProcessFacade process() {
        return processFacade;
    }

    public AppsFacade apps() {
        return appsFacade;
    }

    public FeatureBridge helpers() {
        return featureBridge;
    }

    @Override
    public void close() {
        mockServerFacade.stopAll();
        PROCESS_DATABASE_GATEWAYS.closeAll();
    }

    private DatabaseFacade dbOrNull() {
        DatabaseFacade databaseFacade = databaseFacades.get(config.defaultDatabaseName());
        return databaseFacade == null && !databaseFacades.isEmpty() ? databaseFacades.values().iterator().next() : databaseFacade;
    }

    private static Map<String, DatabaseFacade> createDatabaseFacades(
            FrameworkConfig config, DatabaseNames names, IdentifierFactory identifierFactory) {
        Map<String, DatabaseFacade> facades = new LinkedHashMap<>();
        for (Map.Entry<String, DatabaseTarget> entry : config.toDatabaseTargets(names).entrySet()) {
            DatabasePort gateway = PROCESS_DATABASE_GATEWAYS.acquire(entry.getValue());
            facades.put(entry.getKey(), new DatabaseFacade(
                    names.perWorker() ? new QualifierRewritingDatabase(gateway, names.physicalByLogical()) : gateway,
                    new FixtureRowPreparer(config.toFixturePolicy(entry.getKey()), identifierFactory::randomString)));
        }
        return Collections.unmodifiableMap(facades);
    }
}
