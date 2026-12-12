-- Notification settings move from a row per override to one document per subject.
-- A document rather than rows because these are read whole for one person, written by a
-- full-replace PUT and never filtered: the shape is also what makes the nesting unambiguous,
-- so no CHECK is needed to stop a row claiming two levels at once.

DROP TABLE IF EXISTS notification_settings;

-- The account scope joins the settings the account already keeps. Quiet hours and cadence stay
-- real columns: they are single typed facts about the person, and a future digest must be able to
-- ask "who is on DAILY" without reaching into a document.
ALTER TABLE user_settings
    ADD COLUMN quiet_hours_start TIME,
    ADD COLUMN quiet_hours_end   TIME,
    ADD COLUMN email_cadence     VARCHAR(20) NOT NULL DEFAULT 'IMMEDIATE',
    ADD COLUMN push_cadence      VARCHAR(20) NOT NULL DEFAULT 'IMMEDIATE',
    ADD COLUMN notifications     JSONB;

-- Half a window would silence an arbitrary stretch of the day, so both ends move together.
ALTER TABLE user_settings
    ADD CONSTRAINT ck_user_settings_quiet_hours
        CHECK ((quiet_hours_start IS NULL) = (quiet_hours_end IS NULL)),
    ADD CONSTRAINT ck_user_settings_email_cadence CHECK (email_cadence IN ('IMMEDIATE')),
    ADD CONSTRAINT ck_user_settings_push_cadence  CHECK (push_cadence  IN ('IMMEDIATE'));

-- What one person keeps for one group. Notifications are the first such preference and will not
-- be the last, so this mirrors user_settings rather than being a notification-only table.
CREATE TABLE group_member_settings (
    id_group_member_settings BIGSERIAL PRIMARY KEY,
    group_member_id BIGINT NOT NULL UNIQUE
        REFERENCES group_member(id_group_member) ON DELETE CASCADE,
    notifications JSONB,
    date_created TIMESTAMP NOT NULL DEFAULT NOW(),
    date_updated TIMESTAMP DEFAULT NOW()
);

-- No separate index on group_member_id: the UNIQUE constraint already backs every lookup.
-- Cascading from the membership means a group that is deleted takes these settings with it.

-- Deny-all through the API's anon path (owner connection bypasses it); no policies.
ALTER TABLE group_member_settings ENABLE ROW LEVEL SECURITY;
