-- PostgreSQL. Historic SKU/order rows with NULL fulfillment_mode retain CDK delivery.
BEGIN;
ALTER TABLE products ADD COLUMN IF NOT EXISTS fulfillment_mode varchar(255),
 ADD COLUMN IF NOT EXISTS provider_code varchar(255), ADD COLUMN IF NOT EXISTS upstream_product varchar(255),
 ADD COLUMN IF NOT EXISTS upstream_plan varchar(255);
ALTER TABLE product_specs ADD COLUMN IF NOT EXISTS fulfillment_mode varchar(255),
 ADD COLUMN IF NOT EXISTS provider_code varchar(255), ADD COLUMN IF NOT EXISTS upstream_product varchar(255),
 ADD COLUMN IF NOT EXISTS upstream_plan varchar(255);
ALTER TABLE order_items ADD COLUMN IF NOT EXISTS fulfillment_mode varchar(255),
 ADD COLUMN IF NOT EXISTS provider_code varchar(255), ADD COLUMN IF NOT EXISTS upstream_product varchar(255),
 ADD COLUMN IF NOT EXISTS upstream_plan varchar(255);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS fulfillment_check_at timestamp;
ALTER TABLE card_keys ADD COLUMN IF NOT EXISTS provider_code varchar(255),
 ADD COLUMN IF NOT EXISTS provider_fingerprint varchar(64);
CREATE UNIQUE INDEX IF NOT EXISTS uq_card_provider_fingerprint ON card_keys(provider_fingerprint);
-- Hibernate's original enum check must accept the new states before the first allocation.
ALTER TABLE card_keys DROP CONSTRAINT IF EXISTS card_keys_status_check;
ALTER TABLE card_keys ADD CONSTRAINT card_keys_status_check CHECK(status IN
 ('AVAILABLE','SOLD','LOCKED','INVALID','USED','PROCESSING','REVIEW'));
CREATE INDEX IF NOT EXISTS idx_recharge_key_pool ON card_keys(product_id,spec_id,provider_code,status,created_at);
CREATE INDEX IF NOT EXISTS idx_recharge_paid_order ON orders(fulfillment_check_at,created_at) WHERE status='PAID';

CREATE TABLE IF NOT EXISTS recharge_provider (
 code varchar(255) PRIMARY KEY, enabled boolean NOT NULL DEFAULT false,
 poll_seconds int NOT NULL DEFAULT 10 CHECK(poll_seconds BETWEEN 5 AND 15),
 timeout_seconds int NOT NULL DEFAULT 30 CHECK(timeout_seconds BETWEEN 1 AND 120),
 concurrency int NOT NULL DEFAULT 1 CHECK(concurrency BETWEEN 1 AND 16),last_checked_at timestamp,retry_after timestamp
);
INSERT INTO recharge_provider(code) VALUES ('MOCK'),('AI_CLUB') ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS recharge_task (
 id uuid PRIMARY KEY,created_at timestamp NOT NULL,updated_at timestamp NOT NULL,
 order_id uuid NOT NULL REFERENCES orders(id),order_item_id uuid NOT NULL REFERENCES order_items(id),
 unit_no int NOT NULL CHECK(unit_no>0),user_id uuid,product_id uuid,spec_id uuid,product_title varchar(255),spec_name varchar(255),
 mode varchar(255),provider_code varchar(255),plan varchar(255),card_id uuid REFERENCES card_keys(id),
 request_key varchar(255) UNIQUE NOT NULL,upstream_id varchar(255),sealed_result text,submission_started boolean NOT NULL,
 status varchar(255),upstream_payment_state varchar(255),entitlement_state varchar(255),qualification_state varchar(255),masked_account varchar(255),
 sealed_preflight text,preflight_expires timestamp,progress integer,failure_message varchar(255),request_id varchar(255),sealed_verification text,
 verification_expires_at timestamptz,retry_count integer NOT NULL DEFAULT 0,next_poll timestamp,completed_at timestamp,
 UNIQUE(order_item_id,unit_no)
);
CREATE INDEX IF NOT EXISTS idx_recharge_due ON recharge_task(next_poll);
CREATE INDEX IF NOT EXISTS idx_recharge_order ON recharge_task(order_id);
CREATE TABLE IF NOT EXISTS recharge_task_log (
 id uuid PRIMARY KEY,created_at timestamp NOT NULL,updated_at timestamp NOT NULL,task_id uuid NOT NULL REFERENCES recharge_task(id),
 status varchar(255),detail varchar(255),actor_id uuid,request_id varchar(255)
);
CREATE INDEX IF NOT EXISTS idx_recharge_log_task ON recharge_task_log(task_id);
CREATE TABLE IF NOT EXISTS recharge_mock_redemption (
 request_key varchar(255) PRIMARY KEY,card_digest varchar(255) NOT NULL,ticket_digest varchar(255) NOT NULL, plan varchar(255),created_at timestamptz NOT NULL,polls int NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS recharge_notification (
 id uuid PRIMARY KEY, created_at timestamp NOT NULL,updated_at timestamp NOT NULL,event_key varchar(255) NOT NULL UNIQUE,
 recipient varchar(255),subject varchar(255),body text,delivery_order_id uuid REFERENCES orders(id),
 attempts int NOT NULL DEFAULT 0,next_attempt timestamp,sent_at timestamp
);
CREATE INDEX IF NOT EXISTS idx_notice_due ON recharge_notification(next_attempt);
COMMIT;
