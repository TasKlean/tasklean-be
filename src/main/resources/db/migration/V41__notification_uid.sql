-- A notification is now addressed by uid in the REST API (PATCH /api/notifications/{uid}/read),
-- so its primary key stays internal like every other entity's. It was the last row a client named
-- by its row id, and the last response body carrying one.
--
-- The response published four more: the recipient, the actor, the task and the group. The
-- recipient is gone rather than translated - every notification endpoint is self-scoped, so it
-- could only ever name the caller - and the other three are published as uids.
ALTER TABLE notification ADD COLUMN uid VARCHAR(500);

-- Backfilled rather than defaulted, so the rows already there get one and the column can be NOT
-- NULL. Nothing points at a notification by any means: it is not an audited entity type, so no
-- audit_log.entity_id has ever held one, and there is no reference to repair.
UPDATE notification SET uid = gen_random_uuid()::text WHERE uid IS NULL;

ALTER TABLE notification ALTER COLUMN uid SET NOT NULL;
ALTER TABLE notification ADD CONSTRAINT unique_notification_uid UNIQUE (uid);

-- No index beyond that one: a UNIQUE constraint is backed by one, and the only lookup added here
-- is an equality on the whole uid, paired with the owner so another person's row cannot resolve.
