-- V47 made a due date a civil appointment, but reached only the two columns holding one. A
-- notification keeps its own snapshot of the occurrence as jsonb, by design, so that reading one
-- needs no database and nothing a task later becomes can rewrite it - and that is exactly what put
-- this third copy out of the migration's sight. Every snapshot written before V47 still holds the
-- moment the field used to be, which the day it is now cannot be read from: three of its seven
-- numbers are an hour the type has no place for. One such row aborts the whole query behind the
-- notification list, so the list answers 500 rather than a shorter page.
--
-- Converted on the same rule V47 used, and verified to agree with it: where the round a snapshot
-- names still exists, the day written here is the day V47 wrote on that round.
--
-- Written as ISO text rather than the numeric arrays Hibernate's mapper emits. Both read back, the
-- column already holds a mix of the two, and text is what a person reads when they come to this
-- table asking what went wrong.

UPDATE notification n
SET context = n.context || c.patch
    -- A time ending in :59 is the old "no time chosen" marker and becomes a real absence, as in V47.
    -- dueZone is left out where the group has gone, an absent zone already meaning UTC, which is
    -- the clock such a row was then read on.
FROM (SELECT b.id_notification,
             jsonb_build_object('dueDate', to_char(b.local_due, 'YYYY-MM-DD'))
                 || CASE WHEN EXTRACT(MINUTE FROM b.local_due) = 59 THEN '{}'::jsonb
                         ELSE jsonb_build_object('dueTime', b.local_due::time::text) END
                 || CASE WHEN b.zone IS NULL THEN '{}'::jsonb
                         ELSE jsonb_build_object('dueZone', b.zone) END AS patch
      -- One branch per stored shape, each selecting only rows its own arithmetic can read, and
      -- each guarding that with a CASE: Postgres may evaluate the halves of an AND in either
      -- order, and asking a scalar for its array length is an error, not a false. Read on the
      -- group's own clock, the calendar the task was always meant to be read on.
      FROM (
               -- The moment as Hibernate's mapper writes a LocalDateTime. Hours and minutes are
               -- defaulted so a truncated array still converts rather than becoming null.
               SELECT n2.id_notification,
                      g.time_zone                                                  AS zone,
                      make_timestamp((n2.context -> 'dueDate' ->> 0)::int,
                                     (n2.context -> 'dueDate' ->> 1)::int,
                                     (n2.context -> 'dueDate' ->> 2)::int,
                                     coalesce((n2.context -> 'dueDate' ->> 3)::int, 0),
                                     coalesce((n2.context -> 'dueDate' ->> 4)::int, 0),
                                     coalesce((n2.context -> 'dueDate' ->> 5)::numeric, 0)
                                         + coalesce((n2.context -> 'dueDate' ->> 6)::numeric, 0) / 1e9)
                          AT TIME ZONE 'UTC' AT TIME ZONE coalesce(g.time_zone, 'UTC') AS local_due
               FROM notification n2
                        LEFT JOIN "group" g ON g.uid = n2.context ->> 'groupUid'
               WHERE CASE WHEN jsonb_typeof(n2.context -> 'dueDate') = 'array'
                              THEN jsonb_array_length(n2.context -> 'dueDate') <> 3
                          ELSE false END

               UNION ALL

               -- The same field as ISO text, from a seed that predates V47, so it carries a time
               -- where the type now expects a day alone.
               SELECT n2.id_notification,
                      g.time_zone AS zone,
                      (n2.context ->> 'dueDate')::timestamp
                          AT TIME ZONE 'UTC' AT TIME ZONE coalesce(g.time_zone, 'UTC') AS local_due
               FROM notification n2
                        LEFT JOIN "group" g ON g.uid = n2.context ->> 'groupUid'
               WHERE jsonb_typeof(n2.context -> 'dueDate') = 'string'
                 AND n2.context ->> 'dueDate' LIKE '%T%') b) c
WHERE c.id_notification = n.id_notification;

-- Refuse to finish while a snapshot the application cannot read is still there. A shape this
-- migration did not anticipate would otherwise leave the notification list answering 500 with
-- nothing to say which deploy did it.
DO
$$
    DECLARE
        unreadable bigint;
    BEGIN
        SELECT count(*)
        INTO unreadable
        FROM notification
        WHERE CASE
                  WHEN jsonb_typeof(context -> 'dueDate') = 'array'
                      THEN jsonb_array_length(context -> 'dueDate') <> 3
                  WHEN jsonb_typeof(context -> 'dueDate') = 'string'
                      THEN context ->> 'dueDate' LIKE '%T%'
                  ELSE false END;
        IF unreadable > 0 THEN
            RAISE EXCEPTION 'notification.context holds % due dates in a shape LocalDate cannot read', unreadable;
        END IF;
    END
$$;
