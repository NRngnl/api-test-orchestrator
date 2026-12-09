package io.vtz.apitest.application.service;

public class AppStartException extends RuntimeException {
    private final String app;

    public AppStartException(String app, String message) {
        this(app, message, null);
    }

    public AppStartException(String app, String message, Throwable cause) {
        super(message, cause);
        this.app = app;
    }

    public String app() {
        return app;
    }
}
