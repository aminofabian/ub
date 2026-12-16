-- Supplier replenishment orders: the audit trail of orders the shop generated
-- from supplier history and current stock, then reviewed, downloaded or shared.
-- The order itself is an ordinary Path A purchase order (source = replenishment).

CREATE TABLE supplier_order_activities (
    id                CHAR(36) NOT NULL PRIMARY KEY,
    business_id       CHAR(36) NOT NULL,
    supplier_id       CHAR(36) NOT NULL,
    purchase_order_id CHAR(36) NOT NULL,
    event             VARCHAR(24) NOT NULL,
    actor_user_id     CHAR(36) NULL,
    detail            VARCHAR(500) NULL,
    created_at        TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    KEY idx_supplier_order_activity_order (business_id, purchase_order_id, created_at),
    KEY idx_supplier_order_activity_supplier (business_id, supplier_id, created_at),
    CONSTRAINT fk_supplier_order_activity_business
        FOREIGN KEY (business_id) REFERENCES businesses(id),
    CONSTRAINT fk_supplier_order_activity_supplier
        FOREIGN KEY (supplier_id) REFERENCES suppliers(id),
    CONSTRAINT fk_supplier_order_activity_order
        FOREIGN KEY (purchase_order_id) REFERENCES purchase_orders(id) ON DELETE CASCADE
);

-- The generated-order lookup: waiting draft for this supplier + branch, and the
-- supplier's generated order history.
CREATE INDEX idx_purchase_orders_replenishment
    ON purchase_orders (business_id, supplier_id, source, created_at);
