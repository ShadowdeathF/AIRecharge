ALTER TABLE payment_channels ADD COLUMN IF NOT EXISTS fee_rate numeric(7,6) NOT NULL DEFAULT 0 CHECK (fee_rate BETWEEN 0 AND 1);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS invoice_requested boolean NOT NULL DEFAULT false;
