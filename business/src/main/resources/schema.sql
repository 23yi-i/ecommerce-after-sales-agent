CREATE TABLE IF NOT EXISTS shop_order (
    id VARCHAR(32) PRIMARY KEY, owner_id VARCHAR(64) NOT NULL, product VARCHAR(100) NOT NULL,
    category VARCHAR(32) NOT NULL, policy_version VARCHAR(20) NOT NULL, purchase_status VARCHAR(20) NOT NULL,
    received_at TIMESTAMP NOT NULL
);
CREATE TABLE IF NOT EXISTS after_sale (
    id VARCHAR(36) PRIMARY KEY, order_id VARCHAR(32) NOT NULL UNIQUE,
    owner_id VARCHAR(64) NOT NULL, request_key VARCHAR(36) NOT NULL,
    reason VARCHAR(500) NOT NULL, state VARCHAR(24) NOT NULL, created_at TIMESTAMP NOT NULL,
    UNIQUE (owner_id, request_key), FOREIGN KEY (order_id) REFERENCES shop_order(id)
);
