-- !Ups
-- module_json_validated was written on every draft change but never read
ALTER TABLE modules.module_draft
  DROP COLUMN module_json_validated;

-- !Downs
-- restores the column for older versions, which write it but never read it
ALTER TABLE modules.module_draft
  ADD COLUMN module_json_validated jsonb NOT NULL DEFAULT '{}';

ALTER TABLE modules.module_draft
  ALTER COLUMN module_json_validated DROP DEFAULT;
