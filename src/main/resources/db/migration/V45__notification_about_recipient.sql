-- A notification records whether its recipient is the person the event is about, so a client can
-- render "you were removed from Flat 3B" rather than "Dan removed Alice" to Alice.
--
-- The answer is recipient.memberUid == context.targetMemberUid, and the dispatcher already holds
-- both at the moment it writes the row. Only three raised events are genuinely ambiguous -
-- MEMBER_ADDED, MEMBER_REMOVED and MEMBER_READMITTED, which go to the subject and the group at
-- once - but those are the ones a wrong sentence reads worst on.
--
-- Stored rather than resolved on read, for the reason the context is a snapshot (V43): it is known
-- once, and it has to outlive the membership it was computed from. Resolving it per read would put
-- a membership lookup back into a path deliberately left needing none, and would have to ignore the
-- soft-delete filter besides, MEMBER_REMOVED reaching somebody the roster no longer holds.
--
-- Not an index: no query filters on it. It is rendering input, read with the row it belongs to.

ALTER TABLE notification ADD COLUMN about_recipient BOOLEAN NOT NULL DEFAULT FALSE;

-- Existing rows keep FALSE rather than being backfilled. The membership is not stored, so the true
-- answer cannot be recovered; it could be guessed from the event name for the events whose only
-- recipient rule is SELF, but a migration naming events would fix the catalog in schema, which
-- V43's choice of an unconstrained `event` column exists to avoid. FALSE is the conservative
-- direction - a notification is never claimed to be about somebody it is not - and retention
-- clears these within 30 days.
