-- !Ups
-- the semester plan applies to the whole faculty, regardless of teaching unit and semester, and only holds exam weeks,
-- block weeks and building closures. The lecture period is modelled by schedule.semester_phases, events are bookings
DELETE FROM schedule.semester_plan
WHERE type NOT IN ('exam', 'block', 'closed_building');

-- entries of a kind that overlap, such as those that only differed by teaching unit or semester, merge into the first
WITH ordered AS (
  SELECT
    entry.id,
    entry.type,
    entry."start",
    entry."end",
    max(entry."end") OVER (PARTITION BY entry.type ORDER BY entry."start",
      entry."end",
      entry.id ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING) AS previous_end
  FROM
    schedule.semester_plan entry
),
island AS (
  SELECT
    ordered.*,
    count(*) FILTER (WHERE ordered.previous_end IS NULL
      OR ordered."start" > ordered.previous_end) OVER (PARTITION BY ordered.type ORDER BY ordered."start",
      ordered."end",
      ordered.id) AS number
  FROM
    ordered
),
merged AS (
  SELECT
    (array_agg(island.id ORDER BY island."start", island."end", island.id))[1] AS id,
    min(island."start") AS "start",
    max(island."end") AS "end"
  FROM
    island
  GROUP BY
    island.type,
    island.number
),
widened AS (
  UPDATE
    schedule.semester_plan entry
  SET
    "start" = merged."start",
    "end" = merged."end"
  FROM
    merged
  WHERE
    entry.id = merged.id
    AND (entry."start",
      entry."end") <>(merged."start",
      merged."end"))
DELETE FROM schedule.semester_plan entry
WHERE NOT EXISTS (
    SELECT
    FROM
      merged
    WHERE
      merged.id = entry.id);

ALTER TABLE schedule.semester_plan
  DROP COLUMN teaching_unit,
  DROP COLUMN semester_index,
  DROP COLUMN phase,
  ADD COLUMN label text NULL,
  ALTER COLUMN "start" SET NOT NULL,
  ALTER COLUMN "end" SET NOT NULL;

ALTER TABLE schedule.semester_plan RENAME COLUMN type TO kind;

-- btree_gist provides `=` on text for the exclusion constraint
CREATE EXTENSION IF NOT EXISTS btree_gist;

ALTER TABLE schedule.semester_plan
  ADD CONSTRAINT semester_plan_kind_check CHECK (kind IN ('exam', 'block', 'closed_building')),
  ADD CONSTRAINT semester_plan_range_check CHECK ("start" <= "end"),
  ADD CONSTRAINT semester_plan_no_overlap
  EXCLUDE USING gist(kind WITH =, daterange("start", "end", '[]') WITH &&);

-- reads go through Slick, see database.repo.schedule.SemesterPlanRepository
DROP FUNCTION IF EXISTS schedule.semester_plan_by_now(integer, integer);

DROP FUNCTION IF EXISTS schedule.get_semester_plan(date, date);

-- first and second half of a semester's lecture period. Courses of phase `full` span both halves
CREATE TABLE schedule.semester_phases(
  semester text PRIMARY KEY CHECK (semester ~ '^(wise|sose)_[0-9]{4}$'),
  first_half_start date NOT NULL,
  first_half_end date NOT NULL,
  second_half_start date NOT NULL,
  second_half_end date NOT NULL,
  CHECK (first_half_start <= first_half_end AND first_half_end < second_half_start AND second_half_start <= second_half_end)
);

-- !Downs
DROP TABLE schedule.semester_phases;

ALTER TABLE schedule.semester_plan
  DROP CONSTRAINT semester_plan_no_overlap,
  DROP CONSTRAINT semester_plan_kind_check,
  DROP CONSTRAINT semester_plan_range_check,
  DROP COLUMN label,
  ALTER COLUMN "start" DROP NOT NULL,
  ALTER COLUMN "end" DROP NOT NULL,
  ADD COLUMN teaching_unit uuid NULL REFERENCES core.teaching_unit(id),
  ADD COLUMN semester_index integer[] NULL,
  ADD COLUMN phase text NULL;

ALTER TABLE schedule.semester_plan RENAME COLUMN kind TO TYPE;

