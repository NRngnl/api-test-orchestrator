package io.vtz.apitest.application.port;

import io.vtz.apitest.domain.test.TestRunRequest;
import io.vtz.apitest.domain.test.TestRunResult;

import java.util.List;

public interface KarateRunnerPort {
    TestRunResult run(TestRunRequest request);

    default Session openSession(TestRunRequest baseRequest) {
        return featurePath -> run(baseRequest.withPaths(List.of(featurePath)));
    }

    interface Session extends AutoCloseable {
        TestRunResult runFeature(String featurePath);

        @Override
        default void close() {
        }
    }
}
