package io.vtz.apitest.testsupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class WorkerDatabaseFixtures {
    public static final String SCHEMA = """
            CREATE TABLE customers (
              id INT AUTO_INCREMENT PRIMARY KEY,
              name VARCHAR(100) NOT NULL,
              UNIQUE KEY uq_customers_name (name)
            ) ENGINE=InnoDB;
            CREATE TABLE items (
              id INT AUTO_INCREMENT PRIMARY KEY,
              customer_id INT NOT NULL,
              label VARCHAR(100),
              qty INT NOT NULL DEFAULT 1,
              double_qty INT GENERATED ALWAYS AS (qty * 2) VIRTUAL,
              created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
              KEY idx_items_label (label),
              CONSTRAINT fk_items_customer FOREIGN KEY (customer_id) REFERENCES customers (id)
            ) ENGINE=InnoDB;
            CREATE TABLE zero_ids (id INT AUTO_INCREMENT PRIMARY KEY, note VARCHAR(20)) ENGINE=InnoDB;
            CREATE TABLE audit (id INT AUTO_INCREMENT PRIMARY KEY, note VARCHAR(100)) ENGINE=InnoDB;
            CREATE TABLE gaps (id INT AUTO_INCREMENT PRIMARY KEY, note VARCHAR(20)) ENGINE=InnoDB;
            """;

    public static final String SEED = """
            INSERT INTO customers (name) VALUES ('Jane Doe'), ('日本語 😀');
            INSERT INTO items (customer_id, label, qty) VALUES (1, 'widget', 3), (2, 'gadget', 5), (2, 'gizmo', 7);
            SET SESSION sql_mode = 'NO_AUTO_VALUE_ON_ZERO';
            INSERT INTO zero_ids (id, note) VALUES (0, 'zero'), (5, 'five');
            INSERT INTO gaps (note) VALUES ('a'), ('b'), ('c');
            DELETE FROM gaps WHERE id = 3;
            """;

    public static final String OBJECTS = """
            CREATE VIEW item_labels AS
              SELECT i.id, i.label, c.name AS customer FROM items i JOIN customers c ON c.id = i.customer_id;
            CREATE VIEW item_labels_sorted AS SELECT * FROM item_labels ORDER BY label;
            SET SESSION sql_mode = 'STRICT_TRANS_TABLES,NO_ENGINE_SUBSTITUTION';
            CREATE TRIGGER items_audit AFTER INSERT ON items FOR EACH ROW
              INSERT INTO audit (note) VALUES (CONCAT('item ', NEW.label));
            """;

    private WorkerDatabaseFixtures() {
    }

    public static Path directory(Path root, String name, String... fileNamesAndContents) throws IOException {
        Path directory = Files.createDirectories(root.resolve(name));
        for (int i = 0; i < fileNamesAndContents.length; i += 2) {
            Files.writeString(directory.resolve(fileNamesAndContents[i]), fileNamesAndContents[i + 1]);
        }
        return directory;
    }

    public static Path ordersDirectory(Path root, String name) throws IOException {
        return directory(root, name, "01_schema.sql", SCHEMA, "02_seed.sql", SEED, "03_objects.sql", OBJECTS);
    }
}
