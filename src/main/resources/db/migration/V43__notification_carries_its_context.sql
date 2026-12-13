-- A notification stops holding rendered prose and foreign keys to what it is about, and starts
-- holding the occurrence as a snapshot. Three reasons, all of them one reason: the record has to
-- outlive what it describes.
--
-- Prose goes because the client renders the sentence, which is what makes it translatable -
-- recovering who did what to which task out of a finished sentence means re-parsing the structure
-- that rendering threw away. The targets go because they are provenance, not associations, exactly
-- as an upload's are (V35): a renamed or deleted task must not retroactively rewrite a notification
-- somebody already received. And a snapshot needs no database to read, so a consumer can live
-- outside this process.
--
-- `event` stays an unconstrained VARCHAR, read through NotificationEvent.find. A CHECK would make
-- adding an event a migration, and an enum would make a retired event render a whole list
-- unreadable. The catalog is meant to grow and shrink.
--
-- Altered in place rather than dropped and recreated, so row-level security, the primary key
-- sequence and V41's uid backfill all survive.

ALTER TABLE notification RENAME COLUMN type TO event;

-- Existing rows go rather than being backfilled. A notification before this migration carried
-- its text and nothing else, so there is no occurrence to recover: given an empty document it
-- would render as a notification a client cannot label, under an event name the catalog may no
-- longer hold.
DELETE FROM notification;

ALTER TABLE notification ADD COLUMN context JSONB NOT NULL;

ALTER TABLE notification DROP COLUMN title;

ALTER TABLE notification DROP COLUMN message;

-- Dropping a column takes its foreign key and any index over it along, so fk_notif_created_by,
-- fk_notif_task, fk_notif_group and idx_notif_group_id all go with these three.
ALTER TABLE notification DROP COLUMN created_by;

ALTER TABLE notification DROP COLUMN task_id;

ALTER TABLE notification DROP COLUMN group_id;

-- The list pages by keyset on (date_created, uid), the same shape as the audit feed since V42.
-- idx_notif_user_id is the new index's leading column, so it is covered as a prefix.
DROP INDEX idx_notif_user_id;

CREATE INDEX idx_notif_user_keyset ON notification (user_id, date_created DESC, uid DESC);

-- idx_notif_is_read (user_id, is_read) stays: the summary's unread count is read off it, and the
-- keyset index above cannot serve a count that filters on is_read.
