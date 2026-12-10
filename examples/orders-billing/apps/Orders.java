import com.sun.net.httpserver.HttpExchange;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Map;

public final class Orders {
    private Orders() {
    }

    public static void main(String[] args) throws Exception {
        String billingUrl = Config.env("BILLING_URL");
        Http.serve(Integer.parseInt(Config.env("PORT")), Map.of("/orders", exchange -> orders(exchange, billingUrl)));
    }

    private static void orders(HttpExchange exchange, String billingUrl) throws Exception {
        if (!exchange.getRequestMethod().equals("POST")) {
            Http.send(exchange, 405, "{\"error\":\"method not allowed\"}");
            return;
        }
        Map<String, String> params = Http.params(exchange);
        int amount = Integer.parseInt(params.get("amount"));
        try (Connection db = Db.open("ORDERS")) {
            long id = insert(db, params.get("item"), amount);
            Http.Reply invoice = Http.post(billingUrl + "/invoices?orderId=" + id + "&amount=" + amount, "{}");
            String status = statusFor(invoice);
            update(db, id, status);
            Http.send(exchange, invoice.status() == 201 ? 201 : 502, "{\"id\":%d,\"status\":\"%s\"}".formatted(id, status));
        }
    }

    private static String statusFor(Http.Reply invoice) {
        if (invoice.status() != 201) {
            return "INVOICE_FAILED";
        }
        return invoice.body().contains("\"paymentStatus\":\"approved\"") ? "PAID" : "PAYMENT_DECLINED";
    }

    private static long insert(Connection db, String item, int amount) throws Exception {
        try (PreparedStatement insert = db.prepareStatement(
                "insert into purchase_orders (item, amount, status) values (?, ?, 'PENDING')",
                PreparedStatement.RETURN_GENERATED_KEYS)) {
            insert.setString(1, item);
            insert.setInt(2, amount);
            insert.executeUpdate();
            try (ResultSet keys = insert.getGeneratedKeys()) {
                keys.next();
                return keys.getLong(1);
            }
        }
    }

    private static void update(Connection db, long id, String status) throws Exception {
        try (PreparedStatement update = db.prepareStatement("update purchase_orders set status = ? where id = ?")) {
            update.setString(1, status);
            update.setLong(2, id);
            update.executeUpdate();
        }
    }
}
