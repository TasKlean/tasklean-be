-- Where a day begins. Nothing in this application stored a zone, so every question about what day
-- it is was answered by UTC: whether a round can be recorded, when a repeating task comes round
-- again, what an email prints. For anyone not living on UTC that answer is wrong for part of every
-- day, and at a daylight-saving changeover a repeating task loses a local day outright.
--
-- Two zones, because the product has two kinds of timestamp. A due date is an appointment the group
-- agreed on, so the rules - recordability, the miss sweeper, the recurrence anchor - must all answer
-- from one clock, and the group's is the only one its members share. Everything a person reads is
-- shown in their own clock, which is what user_settings.time_zone carries.
--
-- IANA names, never fixed offsets: an offset does not know the clocks change, so it cannot fix the
-- daylight-saving defect this column exists for. Validated at the API boundary by @ValidTimeZone, so
-- an unknown zone is a 400 naming the field rather than a 500 from the column.

-- Added with a default so existing rows are valid, then dropped: the application always sends a zone
-- (GroupRequest requires it), and a default here would quietly let a future insert mean UTC.
ALTER TABLE "group"
    ADD COLUMN time_zone VARCHAR(64) NOT NULL DEFAULT 'UTC';

ALTER TABLE "group"
    ALTER COLUMN time_zone DROP DEFAULT;

-- Nullable, meaning "not recorded yet": the notification sender then falls back to the group's zone
-- for group news and to UTC for an account notice, which has no group to fall back to. The app keeps
-- it current through the settings endpoint it already calls, so in practice it is populated from the
-- first session rather than left to a prompt nobody would answer.
ALTER TABLE user_settings
    ADD COLUMN time_zone VARCHAR(64);

-- Whether that zone was chosen or picked up from the device.
--   true  - fixed: pinned to a specific zone, so the app leaves time_zone alone
--   false - follows whichever device this person is on, so the app keeps time_zone current
--
-- The server never branches on it. It is stored and returned like theme, for the app to read; what
-- the server reads is time_zone, which therefore always holds a real zone whichever this says. The
-- alternative - a literal 'device' in time_zone itself - would leave the sender with no zone at all
-- for the default case, which is everybody who never opens settings.
ALTER TABLE user_settings
    ADD COLUMN tz_device_fixed BOOLEAN NOT NULL DEFAULT FALSE;
