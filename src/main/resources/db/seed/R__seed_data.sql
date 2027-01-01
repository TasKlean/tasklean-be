-- ============================================================================
-- TasKlean Dev Seed Data (Repeatable Flyway Migration)
-- Runs after all versioned migrations. Re-runs when checksum changes.
-- All inserts are idempotent via ON CONFLICT DO NOTHING.
-- ============================================================================

-- ============================================================================
-- USERS (3 users: Alice is Google-linked, Bob and Charlie are email-based)
-- Platform roles: Alice = SUPER_ADMIN, Charlie = ADMIN (support), Bob = USER —
-- so all three platform roles are available for testing RBAC in dev.
-- ============================================================================
-- bob@ and charlie@ share the dev password "DevPass1!" (valid BCrypt hashes, for testing
-- password login). alice@ is Google-only (NULL hash) and signs in via OAuth.
INSERT INTO "user" (uid, email, password_hash, name, middle_name, last_name, photo_url, google_sub, is_email_verified, role)
VALUES
    ('5039facc-3ea1-48f9-87ad-825c2531a3e9', 'alice@example.com', NULL, 'Alice', NULL, 'Johnson', NULL, 'google-sub-alice-12345', TRUE, 'SUPER_ADMIN'),
    ('52ca49f0-40c9-4a16-b089-3c0bbf865d27', 'bob@example.com', '$2a$10$jTdkeidg0UIXk9VIX6nGxOM808Hcvcn/QPqpyuGfNqrzLAO44l39u', 'Bob', 'James', 'Smith', NULL, NULL, TRUE, 'USER'),
    ('74e61bd9-3971-43b2-8a28-473548ec7000', 'charlie@example.com', '$2a$10$gNzTekvUjXi9hgeWKK1T1uEtMDigYEbbgwNpIb6OhDqn7nKHam5Pq', 'Charlie', NULL, 'Williams', NULL, NULL, TRUE, 'ADMIN')
ON CONFLICT DO NOTHING;

-- ============================================================================
-- DEVICES (2 devices: Alice has a phone, Bob has a browser)
-- ============================================================================
-- Keyed on client_device_id, which is also what keeps the re-run idempotent: V44 dropped
-- device_token, and its unique constraint was what ON CONFLICT caught before.
INSERT INTO device (uid, client_device_id, device_type, device_name, browser_info, os_version, app_version, user_id)
VALUES
    (gen_random_uuid()::text, 'seed-alice-pixel', 'ANDROID', 'Pixel 8', NULL, 'Android 14', '1.0.0',
     (SELECT id_user FROM "user" WHERE email = 'alice@example.com')),
    (gen_random_uuid()::text, 'seed-bob-chrome', 'WEB', 'Chrome Desktop', 'Chrome 126.0', 'Windows 11', '1.0.0',
     (SELECT id_user FROM "user" WHERE email = 'bob@example.com'))
ON CONFLICT DO NOTHING;

-- An IP and user agent so they list as real sign-in sessions in settings. Still UPDATEs, so an
-- existing dev database picks them up rather than only a fresh one.
UPDATE device SET ip_address = '203.0.113.20',
    user_agent = 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/126.0 Mobile'
WHERE client_device_id = 'seed-alice-pixel';
UPDATE device SET ip_address = '203.0.113.10',
    user_agent = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36'
WHERE client_device_id = 'seed-bob-chrome';

-- A live (non-revoked, unexpired) refresh token on Bob's device so the devices list shows an
-- active session on a non-current device, to exercise per-device logout / remove. The token value
-- is a placeholder - it can't authenticate (it isn't the SHA-256 of any real token), it only
-- populates the session state.
INSERT INTO refresh_token (user_id, device_id, token, expires_at, is_revoked)
SELECT d.user_id, d.id_device, 'seed-session-bob-chrome-placeholder',
       NOW() + INTERVAL '14 days', FALSE
FROM device d
WHERE d.client_device_id = 'seed-bob-chrome'
ON CONFLICT DO NOTHING;

-- ============================================================================
-- GROUPS (2 groups: "Apartment 4B" and "Family Home")
-- ============================================================================
-- Two zones on purpose, one either side of UTC, so every timezone defect is reproducible locally
-- rather than only reasoned about: Ljubljana is ahead of UTC and observes summer time, New York is
-- behind it. DO UPDATE rather than DO NOTHING so a database seeded before V46 picks the zones up
-- without being wiped.
INSERT INTO "group" (uid, name, description, photo_uid, invite_code, time_zone)
VALUES
    ('3ac1fa2b-e637-4db0-b74f-7f8c61a33350', 'Apartment 4B', 'Roommates in apartment 4B', NULL, 'APT4B001', 'Europe/Ljubljana'),
    ('7d95edc0-c88b-493b-bf80-dd9414c21512', 'Family Home', 'The Williams family household', NULL, 'FAMLY002', 'America/New_York')
ON CONFLICT (uid) DO UPDATE SET time_zone = EXCLUDED.time_zone;

-- ============================================================================
-- GROUP MEMBERS
-- Alice = GROUP_ADMIN of Apartment 4B, GROUP_MEMBER of Family Home (multi-group user)
-- Bob   = GROUP_MEMBER of Apartment 4B
-- Charlie = GROUP_ADMIN of Family Home, GROUP_MEMBER of Apartment 4B
-- ============================================================================
INSERT INTO group_member (uid, role, user_id, group_id)
VALUES
    ('1f8c4a60-0d21-4c9e-9b4f-2a7e51d0c001', 'GROUP_ADMIN',
     (SELECT id_user FROM "user" WHERE email = 'alice@example.com'),
     (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
    ('1f8c4a60-0d21-4c9e-9b4f-2a7e51d0c002', 'GROUP_MEMBER',
     (SELECT id_user FROM "user" WHERE email = 'bob@example.com'),
     (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
    ('1f8c4a60-0d21-4c9e-9b4f-2a7e51d0c003', 'GROUP_MEMBER',
     (SELECT id_user FROM "user" WHERE email = 'charlie@example.com'),
     (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
    ('1f8c4a60-0d21-4c9e-9b4f-2a7e51d0c004', 'GROUP_ADMIN',
     (SELECT id_user FROM "user" WHERE email = 'charlie@example.com'),
     (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
    ('1f8c4a60-0d21-4c9e-9b4f-2a7e51d0c005', 'GROUP_MEMBER',
     (SELECT id_user FROM "user" WHERE email = 'alice@example.com'),
     (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'))
ON CONFLICT DO NOTHING;

-- ============================================================================
-- CATEGORIES (per group)
-- Apartment 4B: Kitchen, Bathroom, Common Areas
-- Family Home: Indoor, Outdoor
-- ============================================================================
-- Fixed uids, like the tasks below: a dev database is reset often and the frontend addresses
-- these by uid now, so a hardcoded one survives the reset.
INSERT INTO category (uid, name, color, icon, group_id)
VALUES
    ('c1a7f0e2-1111-4a01-9c01-000000000001', 'Kitchen', '#FF6B35', 'kitchen', (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
    ('c1a7f0e2-1111-4a01-9c01-000000000002', 'Bathroom', '#4ECDC4', 'bathroom', (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
    ('c1a7f0e2-1111-4a01-9c01-000000000003', 'Common Areas', '#45B7D1', 'living_room', (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
    ('c1a7f0e2-1111-4a01-9c01-000000000004', 'Indoor', '#96CEB4', 'home', (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
    ('c1a7f0e2-1111-4a01-9c01-000000000005', 'Outdoor', '#FFEAA7', 'garden', (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'))
ON CONFLICT DO NOTHING;

-- ============================================================================
-- TAGS (per group)
-- Apartment 4B: quick, deep-clean, weekly
-- Family Home: morning, weekend, seasonal
-- ============================================================================
INSERT INTO tag (uid, name, color, group_id)
VALUES
    ('7a9d44b8-2222-4b02-9c02-000000000001', 'quick', '#2ECC71', (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
    ('7a9d44b8-2222-4b02-9c02-000000000002', 'deep-clean', '#E74C3C', (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
    ('7a9d44b8-2222-4b02-9c02-000000000003', 'weekly', '#3498DB', (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
    ('7a9d44b8-2222-4b02-9c02-000000000004', 'morning', '#F39C12', (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
    ('7a9d44b8-2222-4b02-9c02-000000000005', 'weekend', '#9B59B6', (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
    ('7a9d44b8-2222-4b02-9c02-000000000006', 'seasonal', '#1ABC9C', (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'))
ON CONFLICT DO NOTHING;

-- ============================================================================
-- TASKS (8 tasks with varied statuses, priorities, recurrence, assignments)
-- ============================================================================

-- Apartment 4B tasks (created by Alice the admin, various assignments)
INSERT INTO task (uid, name, description, priority, recurrence_type, recurrence_pattern, due_date, due_time,
                  requires_photo_proof, estimated_time_minutes, status, group_id, created_by, assigned_to, category_id)
VALUES
    -- Weekly kitchen clean, assigned to Bob, recurring
    ('e26d3a60-e882-4249-9435-7f5ae8a08c30', 'Clean kitchen counters', 'Wipe down all counters and stovetop', 'HIGH', 'WEEKLY',
     NULL, (NOW() + INTERVAL '3 days')::date, TIME '18:00', FALSE, 20, 'TODO',
     (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'alice@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'bob@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     (SELECT id_category FROM category WHERE name = 'Kitchen' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'))),

    -- Bathroom deep clean, assigned to Charlie, requires photo proof
    ('79b4c0c6-567f-464c-b7c8-20c03121a111', 'Deep clean bathroom', 'Scrub tiles, clean toilet, mop floor', 'MEDIUM', 'MONTHLY',
     jsonb_build_object('dayOfMonth', EXTRACT(DAY FROM NOW() + INTERVAL '10 days')::int),
     (NOW() + INTERVAL '10 days')::date, NULL, TRUE, 45, 'TODO',
     (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'alice@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'charlie@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     (SELECT id_category FROM category WHERE name = 'Bathroom' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'))),

    -- Vacuuming, assigned to Alice herself, in progress
    ('60e1f1e7-82a8-49f7-ab7b-d334344e8245', 'Vacuum living room', 'Vacuum carpet and under furniture', 'LOW', 'WEEKLY',
     NULL, (NOW() + INTERVAL '1 day')::date, TIME '09:30', FALSE, 15, 'IN_PROGRESS',
     (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'alice@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'alice@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     (SELECT id_category FROM category WHERE name = 'Common Areas' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'))),

    -- One-off task, no recurrence, completed
    ('452b89e0-6cd5-4293-a8dd-916440b470cf', 'Fix leaky faucet', 'Kitchen sink drips when turned off', 'HIGH', NULL,
     NULL, NULL, NULL, FALSE, 30, 'COMPLETED',
     (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'bob@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'bob@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     (SELECT id_category FROM category WHERE name = 'Kitchen' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'))),

    -- Archived task
    ('b431c977-ff46-4c37-85ef-3368b1d76ecf', 'Replace air freshener', 'Bathroom air freshener ran out', 'LOW', NULL,
     NULL, NULL, NULL, FALSE, 5, 'ARCHIVED',
     (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'charlie@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     NULL,
     (SELECT id_category FROM category WHERE name = 'Bathroom' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'))),

    -- Already past: the only task here the miss sweep has work to do on
    ('c5f0e4a2-1b83-4f67-9d21-8ae45c0b7714', 'Take the bins out', 'Kerbside collection is early', 'HIGH', NULL,
     NULL, (NOW() - INTERVAL '2 days')::date, TIME '08:00', FALSE, 10, 'TODO',
     (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'alice@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'bob@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')),
     NULL)
ON CONFLICT DO NOTHING;

-- Family Home tasks (created by Charlie the admin)
INSERT INTO task (uid, name, description, priority, recurrence_type, recurrence_pattern, due_date, due_time,
                  requires_photo_proof, estimated_time_minutes, status, group_id, created_by, assigned_to, category_id)
VALUES
    -- Daily morning task
    ('d090bf88-ec34-48c8-8d37-e9c6a0412c3f', 'Make beds', 'Make all beds in the house', 'MEDIUM', 'DAILY',
     NULL, (NOW() + INTERVAL '1 day')::date, TIME '07:00', FALSE, 10, 'TODO',
     (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'charlie@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'alice@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
     (SELECT id_category FROM category WHERE name = 'Indoor' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'))),

    -- Weekend outdoor task with photo proof
    ('8650837b-dd07-4d5c-85d3-1106f121f3bf', 'Mow the lawn', 'Front and back yard', 'HIGH', 'WEEKLY',
     NULL, (NOW() + INTERVAL '5 days')::date, TIME '10:00', TRUE, 60, 'TODO',
     (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'charlie@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'charlie@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
     (SELECT id_category FROM category WHERE name = 'Outdoor' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'))),

    -- Unassigned task, no category
    ('1a8a71dc-7df7-4d04-a8ef-614002c1f305', 'Organize garage', 'Sort tools and storage boxes', 'LOW', NULL,
     NULL, NULL, NULL, FALSE, 120, 'TODO',
     (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'charlie@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
     NULL,
     NULL),

    -- Due late in a zone behind UTC, so the group's day and the server's disagree - the
    -- shape every "which day is this" rule used to get wrong.
    ('7f3d9b15-62ac-4e08-b4d6-2c91f05ae833', 'Lock up for the night', 'Doors, windows, porch light', 'MEDIUM', 'DAILY',
     NULL, (NOW() + INTERVAL '2 days')::date, TIME '23:30', FALSE, 5, 'TODO',
     (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'charlie@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
     (SELECT gm.id_group_member FROM group_member gm JOIN "user" u ON gm.user_id = u.id_user WHERE u.email = 'charlie@example.com' AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')),
     NULL)
ON CONFLICT DO NOTHING;

-- ============================================================================
-- TASK TAGS
-- ============================================================================
INSERT INTO task_tag (task_id, tag_id)
VALUES
    -- "Clean kitchen counters" tagged: quick, weekly
    ((SELECT id_task FROM task WHERE name = 'Clean kitchen counters'),
     (SELECT id_tag FROM tag WHERE name = 'quick' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'))),
    ((SELECT id_task FROM task WHERE name = 'Clean kitchen counters'),
     (SELECT id_tag FROM tag WHERE name = 'weekly' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'))),

    -- "Deep clean bathroom" tagged: deep-clean
    ((SELECT id_task FROM task WHERE name = 'Deep clean bathroom'),
     (SELECT id_tag FROM tag WHERE name = 'deep-clean' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'))),

    -- "Make beds" tagged: morning
    ((SELECT id_task FROM task WHERE name = 'Make beds'),
     (SELECT id_tag FROM tag WHERE name = 'morning' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'))),

    -- "Mow the lawn" tagged: weekend, seasonal
    ((SELECT id_task FROM task WHERE name = 'Mow the lawn'),
     (SELECT id_tag FROM tag WHERE name = 'weekend' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'))),
    ((SELECT id_task FROM task WHERE name = 'Mow the lawn'),
     (SELECT id_tag FROM tag WHERE name = 'seasonal' AND group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')))
ON CONFLICT DO NOTHING;

-- ============================================================================
-- TASK COMPLETIONS (3 recorded instances, all done - one of them a day late)
-- ============================================================================
INSERT INTO task_completion (uid, due_date, outcome, minutes, completion_photo_uid, completion_note, date_completed, task_id, group_member_id)
SELECT gen_random_uuid()::text, NULL, 'DONE', 30, NULL, 'Fixed with new washer from hardware store', NOW() - INTERVAL '2 days',
       t.id_task, gm.id_group_member
FROM task t
JOIN group_member gm ON gm.user_id = (SELECT id_user FROM "user" WHERE email = 'bob@example.com')
    AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')
WHERE t.name = 'Fix leaky faucet'
AND NOT EXISTS (SELECT 1 FROM task_completion tc WHERE tc.task_id = t.id_task AND tc.completion_note = 'Fixed with new washer from hardware store');

INSERT INTO task_completion (uid, due_date, outcome, minutes, completion_photo_uid, completion_note, date_completed, task_id, group_member_id)
SELECT gen_random_uuid()::text, (NOW() - INTERVAL '8 days')::date, 'DONE', 20, NULL, 'Counters wiped and stovetop scrubbed', NOW() - INTERVAL '7 days',
       t.id_task, gm.id_group_member
FROM task t
JOIN group_member gm ON gm.user_id = (SELECT id_user FROM "user" WHERE email = 'bob@example.com')
    AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')
WHERE t.name = 'Clean kitchen counters'
AND NOT EXISTS (SELECT 1 FROM task_completion tc WHERE tc.task_id = t.id_task AND tc.completion_note = 'Counters wiped and stovetop scrubbed');

INSERT INTO task_completion (uid, due_date, outcome, minutes, completion_photo_uid, completion_note, date_completed, task_id, group_member_id)
SELECT gen_random_uuid()::text, (NOW() - INTERVAL '30 days')::date, 'DONE', 45, NULL, 'Monthly deep clean done', NOW() - INTERVAL '30 days',
       t.id_task, gm.id_group_member
FROM task t
JOIN group_member gm ON gm.user_id = (SELECT id_user FROM "user" WHERE email = 'charlie@example.com')
    AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')
WHERE t.name = 'Deep clean bathroom'
AND NOT EXISTS (SELECT 1 FROM task_completion tc WHERE tc.task_id = t.id_task AND tc.completion_note = 'Monthly deep clean done');

-- ============================================================================
-- NOTIFICATIONS (mix of read and unread)
-- Since V43 a notification carries no prose and no foreign keys to what it is about: just the
-- event's name and the occurrence as a jsonb snapshot, which is what the client renders from.
-- The uid is generated per row for the same reason audit_log's is: notification.uid is NOT NULL
-- with no default (V41 backfilled rather than defaulted), so leaving it out fails on a fresh
-- database. The "already seeded" guard reads the context rather than a title.
-- ============================================================================
INSERT INTO notification (uid, event, context, is_read, read_at, user_id)
SELECT gen_random_uuid()::text, 'TASK_ASSIGNED',
       jsonb_build_object(
           'groupUid', g.uid, 'groupName', g.name,
           'actorMemberUid', actor.uid, 'actorName', 'Alice',
           'taskUid', t.uid, 'taskName', t.name,
           'targetMemberUid', target.uid, 'targetName', 'Bob'),
       FALSE, NULL,
       target.user_id
FROM "group" g
JOIN task t ON t.group_id = g.id_group AND t.name = 'Clean kitchen counters'
JOIN group_member actor ON actor.group_id = g.id_group
    AND actor.user_id = (SELECT id_user FROM "user" WHERE email = 'alice@example.com')
JOIN group_member target ON target.group_id = g.id_group
    AND target.user_id = (SELECT id_user FROM "user" WHERE email = 'bob@example.com')
WHERE g.invite_code = 'APT4B001'
AND NOT EXISTS (SELECT 1 FROM notification n WHERE n.user_id = target.user_id
    AND n.event = 'TASK_ASSIGNED' AND n.context ->> 'taskUid' = t.uid);

INSERT INTO notification (uid, event, context, is_read, read_at, user_id)
SELECT gen_random_uuid()::text, 'TASK_ASSIGNED',
       jsonb_build_object(
           'groupUid', g.uid, 'groupName', g.name,
           'actorMemberUid', actor.uid, 'actorName', 'Alice',
           'taskUid', t.uid, 'taskName', t.name,
           'targetMemberUid', target.uid, 'targetName', 'Charlie'),
       TRUE, NOW() - INTERVAL '1 day',
       target.user_id
FROM "group" g
JOIN task t ON t.group_id = g.id_group AND t.name = 'Deep clean bathroom'
JOIN group_member actor ON actor.group_id = g.id_group
    AND actor.user_id = (SELECT id_user FROM "user" WHERE email = 'alice@example.com')
JOIN group_member target ON target.group_id = g.id_group
    AND target.user_id = (SELECT id_user FROM "user" WHERE email = 'charlie@example.com')
WHERE g.invite_code = 'APT4B001'
AND NOT EXISTS (SELECT 1 FROM notification n WHERE n.user_id = target.user_id
    AND n.event = 'TASK_ASSIGNED' AND n.context ->> 'taskUid' = t.uid);

-- A round, so one seeded notification carries a due date and a stake set.
INSERT INTO notification (uid, event, context, is_read, read_at, user_id)
SELECT gen_random_uuid()::text, 'ROUND_COMPLETED',
       jsonb_build_object(
           'groupUid', g.uid, 'groupName', g.name,
           'actorMemberUid', actor.uid, 'actorName', 'Bob',
           'taskUid', t.uid, 'taskName', t.name,
           'dueDate', to_char(NOW() - INTERVAL '2 days', 'YYYY-MM-DD'),
           'dueZone', g.time_zone,
           'stakeMemberUids', jsonb_build_array(recipient.uid)),
       TRUE, NOW() - INTERVAL '2 days',
       recipient.user_id
FROM "group" g
JOIN task t ON t.group_id = g.id_group AND t.name = 'Fix leaky faucet'
JOIN group_member actor ON actor.group_id = g.id_group
    AND actor.user_id = (SELECT id_user FROM "user" WHERE email = 'bob@example.com')
JOIN group_member recipient ON recipient.group_id = g.id_group
    AND recipient.user_id = (SELECT id_user FROM "user" WHERE email = 'alice@example.com')
WHERE g.invite_code = 'APT4B001'
AND NOT EXISTS (SELECT 1 FROM notification n WHERE n.user_id = recipient.user_id
    AND n.event = 'ROUND_COMPLETED' AND n.context ->> 'taskUid' = t.uid);

-- A sweep, so one seeded notification names no actor.
INSERT INTO notification (uid, event, context, is_read, read_at, user_id)
SELECT gen_random_uuid()::text, 'TASK_DUE_SOON',
       jsonb_build_object(
           'groupUid', g.uid, 'groupName', g.name,
           'taskUid', t.uid, 'taskName', t.name,
           'targetMemberUid', target.uid, 'targetName', 'Charlie',
           'dueDate', to_char(NOW() + INTERVAL '2 days', 'YYYY-MM-DD'),
           'dueTime', '10:00', 'dueZone', g.time_zone),
       FALSE, NULL,
       target.user_id
FROM "group" g
JOIN task t ON t.group_id = g.id_group AND t.name = 'Mow the lawn'
JOIN group_member target ON target.group_id = g.id_group
    AND target.user_id = (SELECT id_user FROM "user" WHERE email = 'charlie@example.com')
WHERE g.invite_code = 'FAMLY002'
AND NOT EXISTS (SELECT 1 FROM notification n WHERE n.user_id = target.user_id
    AND n.event = 'TASK_DUE_SOON' AND n.context ->> 'taskUid' = t.uid);

-- A group event, so one seeded notification is about no task at all.
INSERT INTO notification (uid, event, context, is_read, read_at, user_id)
SELECT gen_random_uuid()::text, 'MEMBER_JOINED',
       jsonb_build_object(
           'groupUid', g.uid, 'groupName', g.name,
           'actorMemberUid', actor.uid, 'actorName', 'Alice',
           'targetMemberUid', actor.uid, 'targetName', 'Alice'),
       TRUE, NOW() - INTERVAL '5 days',
       recipient.user_id
FROM "group" g
JOIN group_member actor ON actor.group_id = g.id_group
    AND actor.user_id = (SELECT id_user FROM "user" WHERE email = 'alice@example.com')
JOIN group_member recipient ON recipient.group_id = g.id_group
    AND recipient.user_id = (SELECT id_user FROM "user" WHERE email = 'charlie@example.com')
WHERE g.invite_code = 'FAMLY002'
AND NOT EXISTS (SELECT 1 FROM notification n WHERE n.user_id = recipient.user_id
    AND n.event = 'MEMBER_JOINED' AND n.context ->> 'groupUid' = g.uid);

-- ============================================================================
-- AUDIT LOG (sample entries)
-- The uid is generated per row: audit_log.uid is NOT NULL with no default (V26 backfilled
-- rather than defaulted), so a seed that leaves it out fails on a fresh database.
-- ============================================================================
INSERT INTO audit_log (uid, entity_type, entity_id, action, action_message, ip_address, group_member_id, group_id, actor_user_id)
SELECT gen_random_uuid()::text, 'GROUP', g.id_group, 'CREATE', 'Group "Apartment 4B" created', '127.0.0.1',
       gm.id_group_member, g.id_group, gm.user_id
FROM "group" g
JOIN group_member gm ON gm.group_id = g.id_group
    AND gm.user_id = (SELECT id_user FROM "user" WHERE email = 'alice@example.com')
WHERE g.invite_code = 'APT4B001'
AND NOT EXISTS (SELECT 1 FROM audit_log WHERE action = 'CREATE' AND entity_type = 'GROUP' AND entity_id = g.id_group);

INSERT INTO audit_log (uid, entity_type, entity_id, action, action_message, ip_address, group_member_id, group_id, actor_user_id)
SELECT gen_random_uuid()::text, 'TASK', t.id_task, 'CREATE', 'Task "Clean kitchen counters" created', '127.0.0.1',
       gm.id_group_member, (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'), gm.user_id
FROM task t
JOIN group_member gm ON gm.user_id = (SELECT id_user FROM "user" WHERE email = 'alice@example.com')
    AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')
WHERE t.name = 'Clean kitchen counters'
AND NOT EXISTS (SELECT 1 FROM audit_log WHERE action = 'CREATE' AND entity_type = 'TASK' AND entity_id = t.id_task);

INSERT INTO audit_log (uid, entity_type, entity_id, action, action_message, ip_address, group_member_id, group_id, actor_user_id)
SELECT gen_random_uuid()::text, 'TASK', t.id_task, 'UPDATE', 'Task "Fix leaky faucet" marked as COMPLETED', '127.0.0.1',
       gm.id_group_member, (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001'), gm.user_id
FROM task t
JOIN group_member gm ON gm.user_id = (SELECT id_user FROM "user" WHERE email = 'bob@example.com')
    AND gm.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'APT4B001')
WHERE t.name = 'Fix leaky faucet'
AND NOT EXISTS (SELECT 1 FROM audit_log WHERE action = 'UPDATE' AND entity_type = 'TASK' AND entity_id = t.id_task);

INSERT INTO audit_log (uid, entity_type, entity_id, action, action_message, ip_address, group_member_id, group_id, actor_user_id)
SELECT gen_random_uuid()::text, 'GROUP_MEMBER', gm_alice.id_group_member, 'CREATE', 'Alice joined "Family Home"', '127.0.0.1',
       gm_charlie.id_group_member, (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002'), gm_charlie.user_id
FROM group_member gm_alice
JOIN group_member gm_charlie ON gm_charlie.user_id = (SELECT id_user FROM "user" WHERE email = 'charlie@example.com')
    AND gm_charlie.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')
WHERE gm_alice.user_id = (SELECT id_user FROM "user" WHERE email = 'alice@example.com')
    AND gm_alice.group_id = (SELECT id_group FROM "group" WHERE invite_code = 'FAMLY002')
AND NOT EXISTS (SELECT 1 FROM audit_log WHERE action = 'CREATE' AND entity_type = 'GROUP_MEMBER' AND entity_id = gm_alice.id_group_member);

-- ============================================================================
-- USER SETTINGS (only Alice has saved settings; Bob and Charlie exercise the
-- lazy default path, where a read returns the defaults with no row present)
-- ============================================================================
-- Alice pins her zone and keeps quiet hours that run past midnight, which is the case a plain
-- between-test answers false for at every minute.
INSERT INTO user_settings (user_id, theme, locale, time_zone, tz_device_fixed,
                           quiet_hours_start, quiet_hours_end)
SELECT id_user, 'DARK', 'SL', 'Europe/Ljubljana', TRUE, TIME '22:00', TIME '07:00'
FROM "user" WHERE email = 'alice@example.com'
ON CONFLICT (user_id) DO NOTHING;

-- Charlie reads in a zone of his own that is not his group's, which is what makes a notification's
-- due time something to convert rather than copy. Unpinned, so the app keeps it current.
INSERT INTO user_settings (user_id, time_zone, tz_device_fixed)
SELECT id_user, 'America/New_York', FALSE
FROM "user" WHERE email = 'charlie@example.com'
ON CONFLICT (user_id) DO NOTHING;

-- ============================================================================
-- NOTIFICATION SETTINGS (only Bob has any, one choice at each of the three
-- account levels plus one group silence, so the resolver's precedence is
-- visible in dev without a test; every other user stores no document at all
-- and reads exactly as the catalog declares)
-- ============================================================================

-- Both scopes land on bob@ because he is a seeded account that signs in with a
-- password, so the whole chain is reachable in one dev session.
-- Channel: no email about anything. Entity: nothing about rounds of a task on
-- push. Event, and the point of the three levels: being assigned a task still
-- reaches him by email despite the channel being off above it.
INSERT INTO user_settings (user_id, notifications)
SELECT id_user, '{
  "channels": {"email": false},
  "entities": {"TASK_COMPLETION": {"push": false}},
  "events":   {"TASK_ASSIGNED": {"email": true}}
}'::jsonb
FROM "user" WHERE email = 'bob@example.com'
ON CONFLICT (user_id) DO UPDATE SET notifications = EXCLUDED.notifications;

-- A group choice, which can only ever narrow: Bob hears nothing about somebody
-- being added to the first group he belongs to. MEMBER_ADDED rather than any
-- quieter event on purpose - it is push-on by default, so the narrowing is
-- visible in the resolved answer instead of agreeing with it.
INSERT INTO group_member_settings (group_member_id, notifications)
SELECT id_group_member, '{"muted": ["MEMBER_ADDED"]}'::jsonb FROM (
    SELECT gm.id_group_member
    FROM group_member gm
    JOIN "user" u ON u.id_user = gm.user_id
    WHERE u.email = 'bob@example.com' AND gm.is_active = TRUE
    ORDER BY gm.id_group_member
    LIMIT 1
) first_membership
ON CONFLICT (group_member_id) DO NOTHING;
