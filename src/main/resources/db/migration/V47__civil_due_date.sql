-- A due date is a civil appointment, not an instant. "Tuesday at 20:00" means 20:00 on the group's
-- own clock whoever typed it and wherever they were, and "sometime Tuesday" names a day with no time
-- at all. One TIMESTAMP could express neither: the app had to invent 23:59 to stand for "no time",
-- which made a day-long task indistinguishable from one genuinely due a minute before midnight, and
-- every rule about which day a task belongs to had to convert away from the storage format first.
--
-- Two columns, so the stored value says what the person said. A null due_time is the absence itself,
-- not a marker standing in for one, so nothing downstream has to know a magic number.
--
-- next_due_date and task_completion.due_date are left behind deliberately, carrying their original
-- values: nothing reads or writes them after this, and they are what lets the conversion below be
-- checked on an environment that already holds real data. A later migration drops them.

ALTER TABLE task
    ADD COLUMN due_date DATE,
    ADD COLUMN due_time TIME;

-- A time of day with no day to sit on says nothing, so the pair is constrained rather than trusted.
ALTER TABLE task
    ADD CONSTRAINT ck_task_due_time_needs_date CHECK (due_time IS NULL OR due_date IS NOT NULL);

-- Read on the group's own clock, which is the calendar the task was always meant to be read on.
-- Right wherever the person who created it was in the group's zone, which in a shared household is
-- nearly always; wrong by up to a day only for one created while travelling.
--
-- A time ending in :59 is the old "no time chosen" marker and becomes a real absence. The app wrote
-- that marker as 23:59 on whichever clock the creator was on rather than the group's, so it reads
-- back here as :59 of assorted hours - the minute is what survives the offset, not the hour.
-- A one-time reading of historical data: the picker offers half-hour steps, so nothing written from
-- here on can land on :59, and nothing guesses again.
UPDATE task t
SET due_date = l.local_due::date,
    due_time = CASE WHEN EXTRACT(MINUTE FROM l.local_due) = 59 THEN NULL ELSE l.local_due::time END
FROM (SELECT t2.id_task,
             t2.next_due_date AT TIME ZONE 'UTC' AT TIME ZONE g.time_zone AS local_due
      FROM task t2
               JOIN "group" g ON g.id_group = t2.group_id
      WHERE t2.next_due_date IS NOT NULL) l
WHERE l.id_task = t.id_task;

-- The old column keeps its values but has to give up its name, the new one being the same thing
-- said properly. A round is filed by which day it was for: the shortest cadence is a day, so two
-- rounds of one task can never share one, and a task's time moving can no longer strand the round
-- parked on it.
ALTER TABLE task_completion
    RENAME COLUMN due_date TO legacy_due_date;

ALTER TABLE task_completion
    ADD COLUMN due_date DATE;

UPDATE task_completion tc
SET due_date = l.local_due::date
FROM (SELECT tc2.id_task_completion,
             tc2.legacy_due_date AT TIME ZONE 'UTC' AT TIME ZONE g.time_zone AS local_due
      FROM task_completion tc2
               JOIN task t ON t.id_task = tc2.task_id
               JOIN "group" g ON g.id_group = t.group_id
      WHERE tc2.legacy_due_date IS NOT NULL) l
WHERE l.id_task_completion = tc.id_task_completion;

CREATE INDEX idx_task_group_status_due_date ON task (group_id, status, due_date);

-- Not unique yet. Two active rounds of one task collapse onto one local day if an earlier time zone
-- correction compressed them, and a unique index would abort this migration rather than report it.
-- The service already refuses a second round for a day; this is the backstop, promoted once an
-- environment holding real data has been checked:
--   SELECT task_id, due_date FROM task_completion
--   WHERE is_active AND due_date IS NOT NULL GROUP BY 1, 2 HAVING count(*) > 1;
CREATE INDEX idx_tc_task_due_date ON task_completion (task_id, due_date) WHERE is_active;
