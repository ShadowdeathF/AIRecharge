BEGIN;
CREATE TABLE IF NOT EXISTS invoice_profiles (
    id uuid PRIMARY KEY, user_id uuid NOT NULL REFERENCES users(id),
    invoice_type varchar(16) NOT NULL CHECK(invoice_type IN ('NORMAL','SPECIAL')),
    title varchar(255) NOT NULL, tax_id varchar(255), email varchar(255) NOT NULL, address varchar(255),
    phone varchar(255), bank_name varchar(255), bank_account varchar(255), created_at timestamp, updated_at timestamp
);
CREATE INDEX IF NOT EXISTS idx_invoice_profile_user ON invoice_profiles(user_id,created_at);
CREATE TABLE IF NOT EXISTS invoice_applications (
    id uuid PRIMARY KEY, user_id uuid NOT NULL REFERENCES users(id), order_id uuid NOT NULL UNIQUE REFERENCES orders(id),
    source varchar(16) NOT NULL CHECK(source IN ('PRODUCT','RECHARGE')),
    invoice_type varchar(16) NOT NULL CHECK(invoice_type IN ('NORMAL','SPECIAL')),
    status varchar(16) NOT NULL CHECK(status IN ('PENDING','PROCESSING','ISSUED','REJECTED','CANCELLED')),
    title varchar(255) NOT NULL, tax_id varchar(255), email varchar(255) NOT NULL, address varchar(255),
    phone varchar(255), bank_name varchar(255), bank_account varchar(255),
    paid_amount numeric(18,2) NOT NULL CHECK(paid_amount>0), surcharge numeric(18,2) NOT NULL CHECK(surcharge>=0 AND surcharge<=paid_amount),
    requested_amount numeric(18,2) NOT NULL CHECK(requested_amount>0 AND requested_amount<=paid_amount),
    issued_amount numeric(18,2) CHECK(issued_amount>0 AND issued_amount<=requested_amount),
    invoice_number varchar(64) UNIQUE, reason varchar(500), issued_at timestamp, created_at timestamp, updated_at timestamp,
    CHECK(status<>'ISSUED' OR (invoice_number IS NOT NULL AND issued_amount IS NOT NULL AND issued_at IS NOT NULL))
);
CREATE INDEX IF NOT EXISTS idx_invoice_user_created ON invoice_applications(user_id,created_at);
CREATE INDEX IF NOT EXISTS idx_invoice_status_created ON invoice_applications(status,created_at);
CREATE TABLE IF NOT EXISTS invoice_files (
    invoice_id uuid PRIMARY KEY REFERENCES invoice_applications(id), content bytea NOT NULL
);
CREATE TABLE IF NOT EXISTS invoice_events (
    id uuid PRIMARY KEY, invoice_id uuid NOT NULL REFERENCES invoice_applications(id), actor_id uuid NOT NULL,
    action varchar(16) NOT NULL, reason varchar(500), created_at timestamp, updated_at timestamp
);
CREATE INDEX IF NOT EXISTS idx_invoice_event_ref ON invoice_events(invoice_id,created_at);
COMMIT;
