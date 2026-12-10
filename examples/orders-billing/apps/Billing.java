import com.sun.net.httpserver.HttpExchange;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Billing {
    private static final Pattern PAYMENT_STATUS = Pattern.compile("\"status\"\\s*:\\s*\"(\\w+)\"");
    private static final Pattern PAYMENT_REF = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"");

    private Billing() {
    }

    public static void main(String[] args) throws Exception {
        String paymentUrl = Config.env("PAYMENT_URL");
        Http.serve(Integer.parseInt(Config.env("PORT")), Map.of("/invoices", exchange -> invoices(exchange, paymentUrl)));
    }

    private static void invoices(HttpExchange exchange, String paymentUrl) throws Exception {
        switch (exchange.getRequestMethod()) {
            case "POST" -> create(exchange, paymentUrl);
            case "GET" -> find(exchange);
            default -> Http.send(exchange, 405, "{\"error\":\"method not allowed\"}");
        }
    }

    private static void create(HttpExchange exchange, String paymentUrl) throws Exception {
        Map<String, String> params = Http.params(exchange);
        long orderId = Long.parseLong(params.get("orderId"));
        int amount = Integer.parseInt(params.get("amount"));
        Http.Reply charge = Http.post(paymentUrl + "/charges", "{\"orderId\":" + orderId + ",\"amount\":" + amount + "}");
        if (charge.status() != 200) {
            Http.send(exchange, 502, "{\"error\":\"payment provider failed\"}");
            return;
        }
        String paymentStatus = firstGroup(PAYMENT_STATUS, charge.body());
        String paymentRef = firstGroup(PAYMENT_REF, charge.body());
        try (Connection db = Db.open("BILLING");
                PreparedStatement insert = db.prepareStatement(
                        "insert into invoices (order_id, amount, payment_status, payment_ref) values (?, ?, ?, ?)",
                        PreparedStatement.RETURN_GENERATED_KEYS)) {
            insert.setLong(1, orderId);
            insert.setInt(2, amount);
            insert.setString(3, paymentStatus);
            insert.setString(4, paymentRef);
            insert.executeUpdate();
            try (ResultSet keys = insert.getGeneratedKeys()) {
                keys.next();
                Http.send(exchange, 201, json(keys.getLong(1), orderId, amount, paymentStatus, paymentRef));
            }
        }
    }

    private static void find(HttpExchange exchange) throws Exception {
        long orderId = Long.parseLong(Http.params(exchange).get("orderId"));
        try (Connection db = Db.open("BILLING");
                PreparedStatement select = db.prepareStatement(
                        "select id, amount, payment_status, payment_ref from invoices where order_id = ?")) {
            select.setLong(1, orderId);
            try (ResultSet rows = select.executeQuery()) {
                if (!rows.next()) {
                    Http.send(exchange, 404, "{\"error\":\"no invoice\"}");
                    return;
                }
                Http.send(exchange, 200, json(rows.getLong(1), orderId, rows.getInt(2), rows.getString(3), rows.getString(4)));
            }
        }
    }

    private static String json(long id, long orderId, int amount, String paymentStatus, String paymentRef) {
        return "{\"id\":%d,\"orderId\":%d,\"amount\":%d,\"paymentStatus\":\"%s\",\"paymentRef\":\"%s\"}"
                .formatted(id, orderId, amount, paymentStatus, paymentRef);
    }

    private static String firstGroup(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("Unexpected payment provider reply: " + text);
        }
        return matcher.group(1);
    }
}
