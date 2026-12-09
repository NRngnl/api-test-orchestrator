CREATE TABLE invoices (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  order_id BIGINT NOT NULL,
  amount INT NOT NULL,
  payment_status VARCHAR(20) NOT NULL,
  payment_ref VARCHAR(50) NOT NULL,
  UNIQUE KEY uq_invoices_order_id (order_id)
);
