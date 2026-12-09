package io.vtz.apitest.interfaces.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.vtz.apitest.testsupport.StubHttpApp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(value = 180, unit = TimeUnit.SECONDS)
class ApiTestOrchestratorCliEndToEndTest {
    private static final String CONFIG_PROPERTY = "ato.config";

    @TempDir
    Path directory;

    private String savedConfigProperty;
    private PrintStream savedOut;
    private ByteArrayOutputStream out;

    @BeforeEach
    void captureProcessState() {
        savedConfigProperty = System.getProperty(CONFIG_PROPERTY);
        savedOut = System.out;
        out = new ByteArrayOutputStream();
        System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreProcessState() {
        System.setOut(savedOut);
        if (savedConfigProperty == null) {
            System.clearProperty(CONFIG_PROPERTY);
        } else {
            System.setProperty(CONFIG_PROPERTY, savedConfigProperty);
        }
    }

    @Test
    void oneScenarioCallsTwoAppsStartedFromOneConfig() throws IOException {
        int ordersPort = StubHttpApp.freePort();
        int billingPort = StubHttpApp.freePort();
        Path ordersRoot = Files.createDirectories(directory.resolve("orders-root"));
        Path billingRoot = Files.createDirectories(directory.resolve("billing-root"));
        Files.writeString(ordersRoot.resolve("info.txt"), "orders-ok");
        Files.writeString(billingRoot.resolve("info.txt"), "billing-ok");
        Files.writeString(directory.resolve("karate-config.js"), """
                function fn() {
                  const Framework = Java.type("io.vtz.apitest.interfaces.facade.ApiTestOrchestrator");
                  return { ato: Framework.fromEnvironment() };
                }
                """);
        Path feature = Files.writeString(directory.resolve("cross-app.feature"), """
                Feature: two apps

                  Scenario: orders then billing
                    Given url ato.apps().url('orders')
                    And path 'info.txt'
                    When method get
                    Then status 200
                    And match response contains 'orders-ok'
                    Given url ato.apps().url('billing')
                    And path 'info.txt'
                    When method get
                    Then status 200
                    And match response contains 'billing-ok'
                """);
        Path config = Files.writeString(directory.resolve("ato.yml"), """
                apps:
                  orders:
                    command: %s
                    baseUrl: http://127.0.0.1:%d
                    healthIntervalMillis: 50
                  billing:
                    command: %s
                    baseUrl: http://127.0.0.1:%d
                    healthIntervalMillis: 50
                    dependsOn: [orders]
                karate:
                  configDir: %s
                  outputDir: %s
                  outputHtml: false
                """.formatted(
                json(StubHttpApp.serve(ordersPort, ordersRoot)), ordersPort,
                json(StubHttpApp.serve(billingPort, billingRoot)), billingPort,
                directory, directory.resolve("reports")));

        int exitCode = new CommandLine(new ApiTestOrchestratorCli())
                .execute("--config", config.toString(), "--no-color", feature.toString());

        String output = out.toString(StandardCharsets.UTF_8);
        assertEquals(0, exitCode, output);
        assertTrue(output.contains("✅ orders is ready"), output);
        assertTrue(output.contains("✅ billing is ready"), output);
        assertTrue(output.contains("scenarios: 1 | passed: 1 | failed: 0"), output);
    }

    private static String json(Object value) throws IOException {
        return new ObjectMapper().writeValueAsString(value);
    }
}
