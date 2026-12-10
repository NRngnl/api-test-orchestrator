package io.vtz.apitest.testsupport;

import io.vtz.apitest.domain.db.DatabaseTarget;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

public final class LiveMysql implements AutoCloseable {
    public static final String URL_VARIABLE = "ATO_TEST_MYSQL_URL";
    public static final String USER_VARIABLE = "ATO_TEST_MYSQL_USER";
    public static final String PASSWORD_VARIABLE = "ATO_TEST_MYSQL_PASSWORD";
    public static final String REPLICA_URL_VARIABLE = "ATO_TEST_MYSQL_REPLICA_URL";

    private final String prefix = "atot" + UUID.randomUUID().toString().replace("-", "").substring(0, 8) + "_";

    public static DatabaseTarget target() {
        String user = System.getenv(USER_VARIABLE);
        String password = System.getenv(PASSWORD_VARIABLE);
        return new DatabaseTarget(System.getenv(URL_VARIABLE), user == null ? "root" : user, password == null ? "" : password);
    }

    public static DatabaseTarget replicaTarget() {
        DatabaseTarget primary = target();
        return new DatabaseTarget(System.getenv(REPLICA_URL_VARIABLE), primary.username(), primary.password());
    }

    public String name(String base) {
        return prefix + base;
    }

    public String jdbcUrl(String database) {
        return target().jdbcUrl() + database;
    }

    public Connection connect() throws SQLException {
        return connect(target());
    }

    private static Connection connect(DatabaseTarget target) throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", target.username());
        properties.setProperty("password", target.password());
        properties.setProperty("allowMultiQueries", "true");
        return DriverManager.getConnection(target.jdbcUrl(), properties);
    }

    public void execute(String sql) throws SQLException {
        execute(target(), sql);
    }

    public void replicaExecute(String sql) throws SQLException {
        execute(replicaTarget(), sql);
    }

    public List<List<String>> rows(String sql) throws SQLException {
        return rows(target(), sql);
    }

    public String replicaValue(String sql) throws SQLException {
        return rows(replicaTarget(), sql).getFirst().getFirst();
    }

    private static void execute(DatabaseTarget target, String sql) throws SQLException {
        try (Connection connection = connect(target); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static List<List<String>> rows(DatabaseTarget target, String sql) throws SQLException {
        try (Connection connection = connect(target);
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery(sql)) {
            int columns = resultSet.getMetaData().getColumnCount();
            List<List<String>> rows = new ArrayList<>();
            while (resultSet.next()) {
                List<String> row = new ArrayList<>();
                for (int column = 1; column <= columns; column++) {
                    row.add(resultSet.getString(column));
                }
                rows.add(row);
            }
            return rows;
        }
    }

    public String value(String sql) throws SQLException {
        return rows(sql).getFirst().getFirst();
    }

    public List<String> databases() throws SQLException {
        return rows("SELECT SCHEMA_NAME FROM information_schema.SCHEMATA ORDER BY SCHEMA_NAME").stream()
                .map(List::getFirst)
                .filter(name -> name.startsWith(prefix))
                .toList();
    }

    @Override
    public void close() throws SQLException {
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("SET SESSION FOREIGN_KEY_CHECKS = 0");
            for (String database : databases()) {
                statement.execute("DROP DATABASE IF EXISTS `" + database + "`");
            }
        }
        if (!rows("SELECT 1 FROM information_schema.SCHEMATA WHERE SCHEMA_NAME = 'ato_meta'").isEmpty()) {
            execute("DELETE FROM ato_meta.templates WHERE template_name LIKE '" + prefix + "%'");
        }
    }
}
