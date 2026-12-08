BEGIN;
-- PostgreSQL. Old rows keep NULL fee snapshots: their historical fees are unknown.
ALTER TABLE orders ADD COLUMN IF NOT EXISTS payment_fee_rate numeric(8,6);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS payment_fee_amount numeric(12,2);
-- Expand Hibernate's PostgreSQL check constraints without rewriting order values.
ALTER TABLE orders DROP CONSTRAINT IF EXISTS orders_order_type_check;
ALTER TABLE orders ADD CONSTRAINT orders_order_type_check CHECK (order_type IN ('DIRECT','CART','WALLET_RECHARGE'));
ALTER TABLE orders DROP CONSTRAINT IF EXISTS orders_status_check;
ALTER TABLE orders ADD CONSTRAINT orders_status_check CHECK (status IN ('PENDING','PAID','DELIVERED','EXPIRED','REFUNDED'));

CREATE TABLE IF NOT EXISTS user_wallet (
 user_id uuid PRIMARY KEY REFERENCES users(id),
 available_balance numeric(18,2) NOT NULL DEFAULT 0 CHECK (available_balance >= 0),
 frozen_balance numeric(18,2) NOT NULL DEFAULT 0 CHECK (frozen_balance >= 0),
 total_recharged numeric(18,2) NOT NULL DEFAULT 0 CHECK (total_recharged >= 0),
 total_spent numeric(18,2) NOT NULL DEFAULT 0 CHECK (total_spent >= 0),
 total_refunded numeric(18,2) NOT NULL DEFAULT 0 CHECK (total_refunded >= 0),
 status varchar(255) NOT NULL DEFAULT 'ACTIVE'
);
INSERT INTO user_wallet (user_id) SELECT id FROM users ON CONFLICT (user_id) DO NOTHING;

CREATE TABLE IF NOT EXISTS wallet_transaction (
 id uuid PRIMARY KEY, user_id uuid NOT NULL REFERENCES user_wallet(user_id),
 transaction_type varchar(255) NOT NULL CHECK(transaction_type IN ('RECHARGE','PURCHASE','REFUND','ADJUST','FREEZE','UNFREEZE')),
 business_order_id uuid NOT NULL, amount numeric(18,2) NOT NULL CHECK(amount<>0),
 balance_before numeric(18,2) NOT NULL, balance_after numeric(18,2) NOT NULL CHECK(balance_after>=0),
 frozen_before numeric(18,2) NOT NULL, frozen_after numeric(18,2) NOT NULL CHECK(frozen_after>=0),
 actor_id uuid REFERENCES users(id), remark varchar(500), created_at timestamp NOT NULL, updated_at timestamp,
 UNIQUE(user_id,transaction_type,business_order_id), CHECK(balance_before+amount=balance_after)
);
CREATE INDEX IF NOT EXISTS idx_wallet_transaction_user_date ON wallet_transaction(user_id,created_at DESC);
CREATE TABLE IF NOT EXISTS wallet_recharge_order (
 order_id uuid PRIMARY KEY REFERENCES orders(id), user_id uuid NOT NULL REFERENCES users(id),
 credited_amount numeric(10,2) NOT NULL CHECK (credited_amount>0),
 surcharge_rate numeric(8,6) NOT NULL CHECK (surcharge_rate BETWEEN 0 AND 1),
 surcharge_amount numeric(10,2) NOT NULL CHECK (surcharge_amount>=0),
 invoice_type varchar(255) NOT NULL, invoice_snapshot text NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_wallet_recharge_user ON wallet_recharge_order(user_id);
COMMIT;
