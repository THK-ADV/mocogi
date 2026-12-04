-- !Ups
CREATE SCHEMA IF NOT EXISTS courses;

-- course of one or more modules with own courses (neither generic nor child
-- modules), held in one phase of the semester, names are not unique
CREATE TABLE courses.course(
  id uuid PRIMARY KEY,
  name text NOT NULL,
  abbrev text NOT NULL,
  phase text NOT NULL CHECK (phase IN ('first_half', 'second_half', 'full'))
);

CREATE TABLE courses.course_module(
  course uuid NOT NULL REFERENCES courses.course(id) ON DELETE CASCADE,
  module uuid NOT NULL REFERENCES modules.module(id) ON DELETE CASCADE,
  PRIMARY KEY (course, module)
);

-- bootstrapping: one course per group of modules with own courses that are
-- taught together, transitively, named after the module first by title and id
WITH RECURSIVE OWNER AS (
  SELECT
    module.id,
    module.title,
    module.abbrev
  FROM
    modules.module module
  WHERE
    module.module_type <> 'generic_module'
    AND NOT EXISTS (
      SELECT
      FROM
        modules.module_relation relation
      WHERE
        relation.child = module.id)
),
taught_together AS (
  SELECT
    taught_with.module AS source,
    taught_with.module_taught AS target
  FROM
    modules.module_taught_with taught_with
  UNION
  SELECT
    taught_with.module_taught,
    taught_with.module
  FROM
    modules.module_taught_with taught_with
),
reachable(
  module, member
) AS (
  SELECT
    id,
    id
  FROM
    OWNER
  UNION
  SELECT
    reachable.module,
    taught_together.target
  FROM
    reachable
    JOIN taught_together ON taught_together.source = reachable.member
    JOIN OWNER ON owner.id = taught_together.target
),
grouped AS (
  SELECT DISTINCT ON (reachable.module)
    reachable.module,
    member.id AS representative
  FROM
    reachable
    JOIN OWNER member ON member.id = reachable.member
  ORDER BY
    reachable.module,
    member.title,
    member.id
),
named AS (
  SELECT
    gen_random_uuid() AS course,
    owner.id AS representative,
    owner.title,
    owner.abbrev
  FROM
    OWNER
  WHERE
    EXISTS (
      SELECT
      FROM
        grouped
      WHERE
        grouped.representative = owner.id)
),
created AS (
INSERT INTO courses.course(id, name, abbrev, phase)
  SELECT
    course,
    title,
    abbrev,
    'full'
  FROM
    named)
INSERT INTO courses.course_module(course, module)
SELECT
  named.course,
  grouped.module
FROM
  grouped
  JOIN named ON named.representative = grouped.representative;

-- courses model modules taught together, which replaces module_taught_with
DROP TABLE modules.module_taught_with;

UPDATE
  modules.module_draft
SET
  module_json = module_json #- '{metadata,taughtWith}',
  modified_keys = array_to_string(array_remove(string_to_array(modified_keys, ','), 'metadata.taughtWith'), ','),
  keys_to_be_reviewed = array_to_string(array_remove(string_to_array(keys_to_be_reviewed, ','), 'metadata.taughtWith'), ',')
WHERE
  module_json -> 'metadata' -> 'taughtWith' IS NOT NULL;

-- schedule entries, drafts and teaching bookings reference the course of their
-- module or, for a child module, of its parent. The evolution runs in one
-- transaction, so entries of a module without course, e.g. a generic one,
-- abort it at SET NOT NULL
ALTER TABLE schedule.schedule_entry
  ADD COLUMN course uuid REFERENCES courses.course(id);

ALTER TABLE schedule.schedule_entry_draft
  ADD COLUMN course uuid REFERENCES courses.course(id);

ALTER TABLE schedule.booking
  ADD COLUMN course uuid REFERENCES courses.course(id);

UPDATE
  schedule.schedule_entry entry
SET
  course = course_module.course
FROM
  courses.course_module course_module
WHERE
  course_module.module = coalesce((
    SELECT
      relation.parent
    FROM modules.module_relation relation
    WHERE
      relation.child = entry.module), entry.module);

UPDATE
  schedule.schedule_entry_draft draft
SET
  course = course_module.course
FROM
  courses.course_module course_module
WHERE
  course_module.module = coalesce((
    SELECT
      relation.parent
    FROM modules.module_relation relation
    WHERE
      relation.child = draft.module), draft.module);

UPDATE
  schedule.booking booking
SET
  course = course_module.course
FROM
  courses.course_module course_module
WHERE
  course_module.module = coalesce((
    SELECT
      relation.parent
    FROM modules.module_relation relation
    WHERE
      relation.child = booking.module), booking.module);

-- entries of modules taught together coincide now. Keeps the first entry of
-- each group of the same course, type, time and rooms, drafts per plan draft,
-- by series and id, which keeps whole series, with the union of lecturers and
-- POs. Recommended semesters merge by PO, specialization and mandatory flag
WITH member AS (
  SELECT
    entry.*,
    first_value(entry.id) OVER ordered AS keeper,
      count(*) OVER same AS size
      FROM (
        SELECT
          id,
          "start",
          "end",
          NULL::uuid AS plan_draft,
          series_id,
          course,
          course_type,
          rooms,
          lecturer,
          po
        FROM
          schedule.schedule_entry
        UNION ALL
        SELECT
          id,
          "start",
          "end",
          plan_draft,
          series_id,
          course,
          course_type,
          rooms,
          lecturer,
          po
        FROM
          schedule.schedule_entry_draft) entry
WINDOW same AS (PARTITION BY entry.plan_draft,
  entry.course,
  entry.course_type,
  entry."start",
  entry."end",
  ARRAY (
    SELECT
      room
    FROM
      unnest(entry.rooms) room
    ORDER BY
      room)),
  ordered AS (
same
  ORDER BY
    entry.series_id,
    entry.id)
),
coinciding AS (
  SELECT
    *
  FROM
    member
  WHERE
    member.size > 1
),
lecturers AS (
  SELECT
    coinciding.keeper,
    coinciding."start",
    coinciding.plan_draft,
    coalesce(array_agg(DISTINCT lecturer.id ORDER BY lecturer.id) FILTER (WHERE lecturer.id IS NOT NULL), '{}') AS lecturer
  FROM
    coinciding
    LEFT JOIN unnest(coinciding.lecturer) lecturer(id) ON TRUE
  GROUP BY
    coinciding.keeper,
    coinciding."start",
    coinciding.plan_draft
),
po_semesters AS (
  SELECT
    coinciding.keeper,
    coinciding."start",
    coinciding.plan_draft,
    element.value ->> 'po' AS po,
    element.value ->> 'specialization' AS specialization,
(element.value ->> 'mandatory')::boolean AS mandatory,
    coalesce(jsonb_agg(DISTINCT semester.value ORDER BY semester.value) FILTER (WHERE semester.value IS NOT NULL), '[]') AS semesters
  FROM
    coinciding
    CROSS JOIN jsonb_array_elements(coinciding.po) element
    LEFT JOIN jsonb_array_elements(element.value -> 'recommendedSemester') semester ON TRUE
  GROUP BY
    coinciding.keeper,
    coinciding."start",
    coinciding.plan_draft,
    element.value ->> 'po',
    element.value ->> 'specialization',
(element.value ->> 'mandatory')::boolean
),
merged AS (
  SELECT
    lecturers.keeper,
    lecturers."start",
    lecturers.plan_draft,
    lecturers.lecturer,
    coalesce(jsonb_agg(jsonb_build_object('po', po_semesters.po, 'specialization', po_semesters.specialization, 'recommendedSemester', po_semesters.semesters, 'mandatory', po_semesters.mandatory)
      ORDER BY po_semesters.po, po_semesters.specialization, po_semesters.mandatory DESC) FILTER (WHERE po_semesters.keeper IS NOT NULL), '[]') AS po
  FROM
    lecturers
    LEFT JOIN po_semesters ON po_semesters.keeper = lecturers.keeper
      AND po_semesters."start" = lecturers."start"
      AND po_semesters.plan_draft IS NOT DISTINCT FROM lecturers.plan_draft
  GROUP BY
    lecturers.keeper,
    lecturers."start",
    lecturers.plan_draft,
    lecturers.lecturer
),
kept_entries AS (
  UPDATE
    schedule.schedule_entry entry
  SET
    lecturer = merged.lecturer,
    po = merged.po
  FROM
    merged
  WHERE
    merged.plan_draft IS NULL
    AND entry.id = merged.keeper
    AND entry."start" = merged."start"
),
kept_drafts AS (
  UPDATE
    schedule.schedule_entry_draft draft
  SET
    lecturer = merged.lecturer,
    po = merged.po
  FROM
    merged
  WHERE
    merged.plan_draft IS NOT NULL
    AND draft.id = merged.keeper
),
removed_drafts AS (
  DELETE FROM schedule.schedule_entry_draft draft USING coinciding
WHERE coinciding.plan_draft IS NOT NULL
  AND draft.id = coinciding.id
  AND coinciding.id <> coinciding.keeper)
DELETE FROM schedule.schedule_entry entry USING coinciding
WHERE coinciding.plan_draft IS NULL
  AND entry.id = coinciding.id
  AND entry."start" = coinciding."start"
  AND coinciding.id <> coinciding.keeper;

ALTER TABLE schedule.schedule_entry
  DROP COLUMN module,
  ALTER COLUMN course SET NOT NULL;

ALTER TABLE schedule.schedule_entry_draft
  DROP COLUMN module,
  ALTER COLUMN course SET NOT NULL;

-- drops the CHECK of teaching bookings on module as well
ALTER TABLE schedule.booking
  DROP COLUMN module,
  ADD CONSTRAINT booking_teaching_check CHECK ((kind = 'teaching' AND course IS NOT NULL AND course_type IS NOT NULL AND po IS NOT NULL AND jsonb_typeof(po) = 'array' AND jsonb_array_length(po) >= 1) OR (kind IN ('campus', 'faculty') AND course IS NULL AND course_type IS NULL AND po IS NULL));

-- !Downs
-- schedule entries, drafts and bookings reference the first module of their
-- course by title and id again, merged entries stay merged
ALTER TABLE schedule.schedule_entry
  ADD COLUMN module uuid REFERENCES modules.module(id);

ALTER TABLE schedule.schedule_entry_draft
  ADD COLUMN module uuid REFERENCES modules.module(id);

ALTER TABLE schedule.booking
  ADD COLUMN module uuid REFERENCES modules.module(id);

UPDATE
  schedule.schedule_entry entry
SET
  module =(
    SELECT
      course_module.module
    FROM
      courses.course_module course_module
      JOIN modules.module module ON module.id = course_module.module
    WHERE
      course_module.course = entry.course
    ORDER BY
      module.title,
      module.id
    LIMIT 1);

UPDATE
  schedule.schedule_entry_draft draft
SET
  module =(
    SELECT
      course_module.module
    FROM
      courses.course_module course_module
      JOIN modules.module module ON module.id = course_module.module
    WHERE
      course_module.course = draft.course
    ORDER BY
      module.title,
      module.id
    LIMIT 1);

UPDATE
  schedule.booking booking
SET
  module =(
    SELECT
      course_module.module
    FROM
      courses.course_module course_module
      JOIN modules.module module ON module.id = course_module.module
    WHERE
      course_module.course = booking.course
    ORDER BY
      module.title,
      module.id
    LIMIT 1)
WHERE
  booking.course IS NOT NULL;

ALTER TABLE schedule.schedule_entry
  DROP COLUMN course,
  ALTER COLUMN module SET NOT NULL;

ALTER TABLE schedule.schedule_entry_draft
  DROP COLUMN course,
  ALTER COLUMN module SET NOT NULL;

ALTER TABLE schedule.booking
  DROP COLUMN course,
  ADD CONSTRAINT booking_check2 CHECK ((kind = 'teaching' AND module IS NOT NULL AND course_type IS NOT NULL AND po IS NOT NULL AND jsonb_typeof(po) = 'array' AND jsonb_array_length(po) >= 1) OR (kind IN ('campus', 'faculty') AND module IS NULL AND course_type IS NULL AND po IS NULL));

-- restores the table without rows, which module syncs of older versions fill
-- again, and the key, which older versions require in drafts
CREATE TABLE modules.module_taught_with(
  module uuid NOT NULL REFERENCES modules.module(id),
  module_taught uuid NOT NULL REFERENCES modules.module(id),
  PRIMARY KEY (module, module_taught)
);

UPDATE
  modules.module_draft
SET
  module_json = jsonb_set(module_json, '{metadata,taughtWith}', '[]')
WHERE
  module_json -> 'metadata' -> 'taughtWith' IS NULL;

DROP SCHEMA courses CASCADE;

