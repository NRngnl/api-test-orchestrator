package io.vtz.apitest.application.port;

import io.vtz.apitest.domain.app.AppSpec;
import io.vtz.apitest.domain.log.LogEvent;

public interface AppEventsPort {
    void starting(AppSpec app);

    void ready(AppSpec app);

    void stdout(String app, LogEvent event);

    void stderr(String app, String line);
}
