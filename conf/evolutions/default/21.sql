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
WITH RECURSIVE owner AS (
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
reachable (module, member) AS (
  SELECT
    id,
    id
  FROM
    owner
  UNION
  SELECT
    reachable.module,
    taught_together.target
  FROM
    reachable
    JOIN taught_together ON taught_together.source = reachable.member
    JOIN owner ON owner.id = taught_together.target
),
grouped AS (
  SELECT DISTINCT ON (reachable.module)
    reachable.module,
    member.id AS representative
  FROM
    reachable
    JOIN owner member ON member.id = reachable.member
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
    owner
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

-- !Downs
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
