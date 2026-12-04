-- A device and one entry in a chore's history are now addressed by uid in the REST API
-- (/api/devices/{uid}, /api/task-completions/{uid}), so their primary keys stay internal like
-- every other entity's. Both were the last rows a client named by its row id.
--
-- A device could have been addressed by client_device_id instead, which already exists: it is
-- nullable (push-only rows have none), client-supplied, and unique only per user, so it can
-- address neither every row nor one row globally. It is also the trust input behind X-Device-Ip,
-- which is reason enough not to make it the address as well.
ALTER TABLE device ADD COLUMN uid VARCHAR(500);
ALTER TABLE task_completion ADD COLUMN uid VARCHAR(500);

-- Backfilled rather than defaulted, so rows that are already there get one and the column can be
-- NOT NULL. Nothing points at either table by uid yet, so there is no reference to repair: a
-- device is named only by its own endpoints, and a round of a chore is audited on the TASK, so no
-- audit_log.entity_id has ever held a task_completion id.
UPDATE device SET uid = gen_random_uuid()::text WHERE uid IS NULL;
UPDATE task_completion SET uid = gen_random_uuid()::text WHERE uid IS NULL;

ALTER TABLE device ALTER COLUMN uid SET NOT NULL;
ALTER TABLE device ADD CONSTRAINT unique_device_uid UNIQUE (uid);
ALTER TABLE task_completion ALTER COLUMN uid SET NOT NULL;
ALTER TABLE task_completion ADD CONSTRAINT unique_task_completion_uid UNIQUE (uid);

-- No index beyond those: a UNIQUE constraint is backed by one, and every lookup added here is an
-- equality on the whole uid. The history keyset still breaks ties on id_task_completion, so
-- idx_tc_task_completed (V34) is unaffected.
