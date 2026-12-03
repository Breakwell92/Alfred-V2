-- Rows tombstoned by a sync merge point at the surviving row, so later pushes that
-- still use the old id can be redirected.
ALTER TABLE people ADD COLUMN merged_into TEXT;
ALTER TABLE facts ADD COLUMN merged_into TEXT;
