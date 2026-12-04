-- A category and a tag are now addressed by uid in the REST API (/api/categories/{uid},
-- /api/tags/{uid}), so their primary keys stay internal like every other entity's. A tag is the
-- one that forced it: TagResponse is embedded in every task's response, so the board handed a PK
-- to the frontend on every read.
ALTER TABLE category ADD COLUMN uid VARCHAR(500);
ALTER TABLE tag ADD COLUMN uid VARCHAR(500);

-- Backfilled rather than defaulted, so rows that are already there get one and the column can be
-- NOT NULL. The audit trail keeps storing the primary key in entity_id, which is what resolves an
-- existing entry's reference to the uid added here - no trail written before this is orphaned.
UPDATE category SET uid = gen_random_uuid()::text WHERE uid IS NULL;
UPDATE tag SET uid = gen_random_uuid()::text WHERE uid IS NULL;

ALTER TABLE category ALTER COLUMN uid SET NOT NULL;
ALTER TABLE category ADD CONSTRAINT unique_category_uid UNIQUE (uid);
ALTER TABLE tag ALTER COLUMN uid SET NOT NULL;
ALTER TABLE tag ADD CONSTRAINT unique_tag_uid UNIQUE (uid);

-- No index beyond those: a UNIQUE constraint is backed by one, and every lookup here is an
-- equality on the whole uid, which that index already serves.
