-- !Ups
-- rooms and identity references are shared by schedule and exam planning
ALTER TABLE schedule.room SET SCHEMA core;

-- exam functions move to the exams schema, see conf/sql/functions.sql, which must be reapplied
DROP FUNCTION IF EXISTS schedule.identity_ref(core.identity);

DROP FUNCTION IF EXISTS exams.exam_pool(text, text[], text[]);

DROP FUNCTION IF EXISTS schedule.set_exam_room_drafts(uuid, jsonb);

DROP FUNCTION IF EXISTS schedule.get_exam_entries(uuid, text, uuid[], timestamptz, timestamptz);

DROP FUNCTION IF EXISTS schedule.get_invigilations(text, boolean, integer, integer);

DROP FUNCTION IF EXISTS schedule.exam_plan_has_unpublished_changes(uuid);

DROP FUNCTION IF EXISTS schedule.publish_exam_plan(uuid);

-- exam plan of a semester and exam phase, published any number of times until it is closed, which is final. The
-- phase is validated by the application against models.core.ExamPhases
CREATE TABLE exams.exam_plan(
  id uuid PRIMARY KEY,
  semester text NOT NULL CHECK (semester ~ '^(wise|sose)_[0-9]{4}$'),
  phase text NOT NULL,
  created_at timestamp NOT NULL,
  updated_at timestamp NOT NULL,
  published_at timestamp NULL,
  closed_at timestamp NULL,
  UNIQUE (semester, phase)
);

-- every exam plan draft splits into one plan per phase of its appointments and published copies, the first phase
-- keeps the id. Plans without any are dropped. As there is one exam plan draft per semester, the following statements
-- find the plans of a draft by its semester
INSERT INTO exams.exam_plan(id, semester, phase, created_at, updated_at, published_at)
SELECT
  CASE WHEN row_number() OVER (PARTITION BY plan_draft.id ORDER BY phased.phase) = 1 THEN
    plan_draft.id
  ELSE
    gen_random_uuid()
  END,
  plan_draft.semester,
  phased.phase,
  plan_draft.created_at,
  plan_draft.updated_at,
  plan_draft.published_at
FROM (
  SELECT
    draft.plan_draft,
    draft.phase
  FROM
    schedule.exam_entry_draft draft
  UNION
  SELECT
    live.source_plan_draft,
    live.phase
  FROM
    schedule.exam_entry live) phased
  JOIN schedule.plan_draft plan_draft ON plan_draft.id = phased.plan_draft
WHERE
  plan_draft.kind = 'exam';

ALTER TABLE schedule.exam_pool_config SET SCHEMA exams;

ALTER TABLE schedule.exam_entry_draft SET SCHEMA exams;

ALTER TABLE schedule.exam_room_draft SET SCHEMA exams;

ALTER TABLE schedule.exam_entry SET SCHEMA exams;

ALTER TABLE schedule.exam_room SET SCHEMA exams;

-- published copies follow their source draft, those of deleted drafts their own phase
ALTER TABLE exams.exam_entry RENAME COLUMN source_plan_draft TO source_plan;

ALTER INDEX exams.idx_exam_entry_source_plan_draft RENAME TO idx_exam_entry_source_plan;

UPDATE
  exams.exam_entry live
SET
  source_plan = exam_plan.id
FROM
  schedule.plan_draft plan_draft
  JOIN exams.exam_plan exam_plan ON exam_plan.semester = plan_draft.semester
WHERE
  plan_draft.id = live.source_plan
  AND plan_draft.kind = 'exam'
  AND exam_plan.phase = coalesce((
    SELECT
      draft.phase
    FROM exams.exam_entry_draft draft
    WHERE
      draft.id = live.source_exam_entry_draft), live.phase)
  AND exam_plan.id <> live.source_plan;

-- an appointment's phase is its plan's phase
ALTER TABLE exams.exam_entry_draft
  DROP CONSTRAINT exam_entry_draft_plan_draft_fkey;

ALTER TABLE exams.exam_entry_draft RENAME COLUMN plan_draft TO plan;

ALTER INDEX exams.idx_exam_entry_draft_plan_draft RENAME TO idx_exam_entry_draft_plan;

UPDATE
  exams.exam_entry_draft draft
SET
  plan = exam_plan.id
FROM
  schedule.plan_draft plan_draft
  JOIN exams.exam_plan exam_plan ON exam_plan.semester = plan_draft.semester
WHERE
  plan_draft.id = draft.plan
  AND plan_draft.kind = 'exam'
  AND exam_plan.phase = draft.phase
  AND exam_plan.id <> draft.plan;

ALTER TABLE exams.exam_entry_draft
  DROP COLUMN phase,
  ADD FOREIGN KEY (plan) REFERENCES exams.exam_plan(id) ON DELETE CASCADE;

-- each plan of a split draft gets its pool configuration without the semester, which is the plan's one
ALTER TABLE exams.exam_pool_config
  DROP CONSTRAINT exam_pool_config_plan_draft_fkey;

ALTER TABLE exams.exam_pool_config RENAME COLUMN plan_draft TO plan;

INSERT INTO exams.exam_pool_config(plan, config)
SELECT
  exam_plan.id,
  pool_config.config
FROM
  exams.exam_pool_config pool_config
  JOIN schedule.plan_draft plan_draft ON plan_draft.id = pool_config.plan
  JOIN exams.exam_plan exam_plan ON exam_plan.semester = plan_draft.semester
WHERE
  plan_draft.kind = 'exam'
  AND exam_plan.id <> plan_draft.id;

DELETE FROM exams.exam_pool_config pool_config
WHERE NOT EXISTS (
    SELECT
    FROM
      exams.exam_plan plan
    WHERE
      plan.id = pool_config.plan);

UPDATE
  exams.exam_pool_config
SET
  config = config - 'semester';

ALTER TABLE exams.exam_pool_config
  ADD FOREIGN KEY (plan) REFERENCES exams.exam_plan(id) ON DELETE CASCADE;

-- plan drafts are schedule plans only
DELETE FROM schedule.plan_draft
WHERE kind = 'exam';

DROP INDEX schedule.idx_plan_draft_one_active;

ALTER TABLE schedule.plan_draft
  DROP COLUMN kind,
  ADD UNIQUE (semester);

-- !Downs
ALTER TABLE schedule.plan_draft
  DROP CONSTRAINT plan_draft_semester_key,
  ADD COLUMN kind text NOT NULL DEFAULT 'schedule' CHECK (kind IN ('schedule', 'exam'));

ALTER TABLE schedule.plan_draft
  ALTER COLUMN kind DROP DEFAULT;

CREATE UNIQUE INDEX idx_plan_draft_one_active ON schedule.plan_draft(kind, semester);

-- the exam plans of a semester merge into the first one by creation and id, which keeps only its pool configuration.
-- As there is one exam plan draft per semester, the following statements find the draft of a plan by its semester
INSERT INTO schedule.plan_draft(id, kind, semester, created_at, updated_at, published_at)
SELECT
  (array_agg(plan.id ORDER BY plan.created_at, plan.id))[1],
  'exam',
  plan.semester,
  min(plan.created_at),
  max(plan.updated_at),
  max(plan.published_at)
FROM
  exams.exam_plan plan
GROUP BY
  plan.semester;

ALTER TABLE exams.exam_pool_config
  DROP CONSTRAINT exam_pool_config_plan_fkey;

DELETE FROM exams.exam_pool_config pool_config
WHERE NOT EXISTS (
    SELECT
    FROM
      schedule.plan_draft plan_draft
    WHERE
      plan_draft.id = pool_config.plan);

UPDATE
  exams.exam_pool_config pool_config
SET
  config = pool_config.config || jsonb_build_object('semester', plan.semester)
FROM
  exams.exam_plan plan
WHERE
  plan.id = pool_config.plan;

ALTER TABLE exams.exam_pool_config RENAME COLUMN plan TO plan_draft;

ALTER TABLE exams.exam_pool_config
  ADD FOREIGN KEY (plan_draft) REFERENCES schedule.plan_draft(id) ON DELETE CASCADE;

ALTER TABLE exams.exam_entry_draft
  ADD COLUMN phase text;

UPDATE
  exams.exam_entry_draft draft
SET
  phase = plan.phase
FROM
  exams.exam_plan plan
WHERE
  plan.id = draft.plan;

ALTER TABLE exams.exam_entry_draft
  ALTER COLUMN phase SET NOT NULL,
  DROP CONSTRAINT exam_entry_draft_plan_fkey;

UPDATE
  exams.exam_entry_draft draft
SET
  plan = plan_draft.id
FROM
  exams.exam_plan exam_plan
  JOIN schedule.plan_draft plan_draft ON plan_draft.kind = 'exam'
    AND plan_draft.semester = exam_plan.semester
WHERE
  exam_plan.id = draft.plan
  AND plan_draft.id <> draft.plan;

ALTER TABLE exams.exam_entry_draft RENAME COLUMN plan TO plan_draft;

ALTER INDEX exams.idx_exam_entry_draft_plan RENAME TO idx_exam_entry_draft_plan_draft;

ALTER TABLE exams.exam_entry_draft
  ADD FOREIGN KEY (plan_draft) REFERENCES schedule.plan_draft(id) ON DELETE CASCADE;

UPDATE
  exams.exam_entry live
SET
  source_plan = plan_draft.id
FROM
  exams.exam_plan exam_plan
  JOIN schedule.plan_draft plan_draft ON plan_draft.kind = 'exam'
    AND plan_draft.semester = exam_plan.semester
WHERE
  exam_plan.id = live.source_plan
  AND plan_draft.id <> live.source_plan;

ALTER TABLE exams.exam_entry RENAME COLUMN source_plan TO source_plan_draft;

ALTER INDEX exams.idx_exam_entry_source_plan RENAME TO idx_exam_entry_source_plan_draft;

ALTER TABLE exams.exam_room SET SCHEMA schedule;

ALTER TABLE exams.exam_entry SET SCHEMA schedule;

ALTER TABLE exams.exam_room_draft SET SCHEMA schedule;

ALTER TABLE exams.exam_entry_draft SET SCHEMA schedule;

ALTER TABLE exams.exam_pool_config SET SCHEMA schedule;

DROP TABLE exams.exam_plan;

DROP FUNCTION IF EXISTS core.identity_ref(core.identity);

DROP FUNCTION IF EXISTS exams.exam_pool(uuid, text[], text[]);

DROP FUNCTION IF EXISTS exams.set_exam_room_drafts(uuid, jsonb);

DROP FUNCTION IF EXISTS exams.get_exam_entries(uuid, text, uuid[], timestamptz, timestamptz);

DROP FUNCTION IF EXISTS exams.get_invigilations(text, boolean, integer, integer);

DROP FUNCTION IF EXISTS exams.exam_plan_has_unpublished_changes(uuid);

DROP FUNCTION IF EXISTS exams.publish_exam_plan(uuid);

ALTER TABLE core.room SET SCHEMA schedule;

