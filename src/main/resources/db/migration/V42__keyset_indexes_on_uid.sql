-- Both keyset-paged feeds broke a tie on the row id, so the cursor handed one out: Base64 is
-- encoding, not secrecy, and the id read straight out of it. Every composite that carried the
-- sort key is rebuilt on the uid instead, which is the only identifier these feeds publish.
--
-- A tiebreak needs only a total, stable order, so a random uid serves: it is compared only among
-- rows sharing one identical timestamp, never across. Entries roughly double in width (~36 bytes
-- to ~68), per-page cost is unchanged at one leaf page plus the same heap fetches, and the row
-- count is the only read that feels it. Default collation serves a range scan; text_pattern_ops
-- is for LIKE prefixes, not this.
--
-- Rebuilt rather than added alongside: each old index is covered by its replacement's leading
-- columns, and an unread index still costs on every insert.

DROP INDEX idx_al_group_keyset;

CREATE INDEX idx_al_group_keyset ON audit_log (group_id, date_created DESC, uid DESC);

DROP INDEX idx_al_entity_keyset;

CREATE INDEX idx_al_entity_keyset ON audit_log (entity_type, entity_id, date_created DESC, uid DESC);

DROP INDEX idx_al_group_actor_keyset;

CREATE INDEX idx_al_group_actor_keyset
    ON audit_log (group_id, actor_user_id, date_created DESC, uid DESC);

-- findLatestByTask still orders by (date_completed DESC, id_task_completion DESC), because there
-- the tiebreak decides which round an undo takes back and so has to be insertion order. It is
-- served by this index's leading columns and sorts only among rows sharing an instant.
DROP INDEX idx_tc_task_completed;

CREATE INDEX idx_tc_task_completed
    ON task_completion (task_id, date_completed DESC, uid DESC);
