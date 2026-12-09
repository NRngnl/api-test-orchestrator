import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

final class Db {
    private Db() {
    }

    static Connection open(String prefix) throws SQLException {
        String url = "jdbc:mysql://" + Config.env(prefix + "_DB_HOST") + "/" + Config.env(prefix + "_DB_NAME");
        return DriverManager.getConnection(url, Config.env(prefix + "_DB_USER"), Config.env(prefix + "_DB_PASSWORD"));
    }
}
