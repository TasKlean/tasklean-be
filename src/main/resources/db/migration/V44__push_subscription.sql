-- Where a push goes, per device. Replaces the device_token column V2 created for a push transport
-- this application never shipped: a Web Push subscription is three values, not one token, and the
-- browser issues it per service-worker registration rather than per account.
--
-- Its own table rather than three more columns on device, because device is in the authentication
-- hot path - every token refresh and every badge poll loads and saves that row, with no
-- @DynamicUpdate, so a 500-character endpoint living there would be rewritten each time.
--
-- No is_active, and so the third exception to the soft-delete rule after task_tag and notification.
-- A subscription's existence is the per-device switch: a hidden row is still a live push address,
-- and with uniqueness on the device a kept one would stop the owner ever subscribing again.
-- Nothing is lost either - the browser holds the real subscription, so a row deleted here is
-- re-created by re-subscribing, not gone for good.

CREATE TABLE push_subscription
(
    id_push_subscription BIGSERIAL PRIMARY KEY,
    uid                  VARCHAR(500)  NOT NULL UNIQUE,
    device_id            BIGINT        NOT NULL UNIQUE,
    -- Opaque and third-party, so bounded generously: Google's run to about 190 characters and
    -- Microsoft's to about 400, and nothing in the standard caps them.
    endpoint             VARCHAR(1000) NOT NULL,
    p256dh               VARCHAR(255)  NOT NULL,
    auth                 VARCHAR(255)  NOT NULL,
    date_created         TIMESTAMP     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    date_updated         TIMESTAMP,
    CONSTRAINT fk_push_sub_device FOREIGN KEY (device_id) REFERENCES device (id_device)
);

-- Deliberately not unique. Two accounts signed in on one browser hold two device rows carrying the
-- same endpoint, the browser issuing one per service-worker registration, so a unique index here
-- would make the second account's subscribe fail. The index is for the reported-gone delete, which
-- names the endpoint because a 410 kills every row that holds it rather than only the one that
-- failed.
CREATE INDEX idx_push_sub_endpoint ON push_subscription (endpoint);

ALTER TABLE push_subscription ENABLE ROW LEVEL SECURITY;

-- The column it replaces, and the index over it. Nothing read it: the endpoint that wrote it
-- registered a device with no client_device_id, so that row could never be matched to a session,
-- and it went with this migration.
DROP INDEX IF EXISTS idx_device_token;

ALTER TABLE device DROP COLUMN device_token;
