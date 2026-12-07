BEGIN;
CREATE TABLE IF NOT EXISTS epay_channel_revision (
    id uuid PRIMARY KEY,
    channel_id uuid NOT NULL REFERENCES payment_channels(id),
    channel_code varchar(255) NOT NULL,
    config_data text NOT NULL
);
ALTER TABLE payment_channels ADD COLUMN IF NOT EXISTS epay_revision_id uuid REFERENCES epay_channel_revision(id);
ALTER TABLE orders ADD COLUMN IF NOT EXISTS epay_revision_id uuid REFERENCES epay_channel_revision(id);

-- The stable initial revision ID makes the backfill repeatable after later credential rotations.
WITH initial AS (
    INSERT INTO epay_channel_revision(id,channel_id,channel_code,config_data)
    SELECT c.id,c.id,c.channel_code,c.config_data FROM payment_channels c
    WHERE c.provider_type='epay' AND c.channel_code IN ('alipay','wechat')
      AND c.config_data IS NOT NULL AND c.epay_revision_id IS NULL
    ON CONFLICT(id) DO NOTHING RETURNING id
)
UPDATE payment_channels c SET epay_revision_id=i.id FROM initial i WHERE c.id=i.id;

-- Include disabled and soft-deleted channels as well as expired orders for late receipts.
-- A reused channel code has no reliable legacy binding. Keep such orders for manual matching.
UPDATE orders o SET epay_revision_id=c.id
FROM payment_channels c JOIN epay_channel_revision r ON r.id=c.id
WHERE o.epay_revision_id IS NULL AND o.payment_method=c.channel_code
  AND c.provider_type='epay' AND c.channel_code IN ('alipay','wechat')
  AND NOT EXISTS (SELECT 1 FROM payment_channels other
                  WHERE other.channel_code=c.channel_code AND other.id<>c.id);
COMMIT;
