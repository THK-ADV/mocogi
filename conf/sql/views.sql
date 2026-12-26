DROP MATERIALIZED VIEW IF EXISTS core.study_program_view CASCADE;

-- Denormalizes study programs, degrees, POs, and optional specializations into a
-- single PO-centric row set. Downstream views and module lookups use it as the
-- canonical source for study-program context.
CREATE MATERIALIZED VIEW core.study_program_view AS
SELECT
  study_program.de_label AS sp_de_label,
  study_program.en_label AS sp_en_label,
  study_program.id AS sp_id,
  study_program.abbreviation AS sp_abbrev,
  degree.id AS degree_id,
  degree.de_label AS degree_de_label,
  degree.en_label AS degree_en_label,
  degree.de_desc AS degree_de_desc,
  degree.en_desc AS degree_en_desc,
  po.id AS po_id,
  po.version AS po_version,
  po.date_from,
  po.date_to,
  spec.label AS spec_label,
  spec.id AS spec_id
FROM
  core.study_program
  JOIN core.degree ON study_program.degree = degree.id
  JOIN core.po ON po.study_program = study_program.id
  -- the PO itself and each of its specializations
  CROSS JOIN LATERAL (
    SELECT
      NULL AS id,
      NULL AS label
  UNION ALL
  SELECT
    specialization.id,
    specialization.label
  FROM
    core.specialization
  WHERE
    specialization.po = po.id) spec
ORDER BY
  sp_id,
  po_id,
  degree_id,
  spec_id;

-- Filters `study_program_view` down to regulations that are still valid today.
-- Future POs remain visible here so callers can prepare upcoming regulations
-- without seeing expired ones.
CREATE VIEW core.study_program_view_not_expired AS
SELECT
  *
FROM
  core.study_program_view
WHERE
  date_to IS NULL
  OR date_to >= now();

-- Filters `study_program_view` to regulations that are active right now.
-- Use this when callers should ignore both expired and not-yet-active POs.
CREATE VIEW core.study_program_view_currently_active AS
SELECT
  *
FROM
  core.study_program_view
WHERE
  date_from <= now()
  AND (date_to IS NULL
    OR date_to >= now());

-- Pre-aggregates the extended module API shape into one row per module with JSON
-- arrays for module management and study-program associations. This keeps the
-- expensive row explosion in SQL instead of rebuilding the shape in Scala.
CREATE MATERIALIZED VIEW modules.module_view AS
WITH management AS (
  SELECT
    responsibility.module,
    jsonb_agg(jsonb_build_object('id', identity.id, 'abbreviation', coalesce(identity.abbreviation, ''), 'kind', identity.kind, 'title', identity.title, 'firstname', coalesce(identity.firstname, ''), 'lastname', coalesce(identity.lastname, ''))) AS "moduleManagement"
  FROM
    modules.module_responsibility responsibility
    JOIN core.identity ON identity.id = responsibility.identity
  WHERE
    responsibility.responsibility_type = 'module_management'
  GROUP BY
    responsibility.module
),
relation AS (
  SELECT
    module,
    po,
    specialization,
    recommended_semester,
    TRUE AS mandatory
  FROM
    modules.module_po_mandatory
  UNION ALL
  SELECT
    module,
    po,
    specialization,
    recommended_semester,
    FALSE
  FROM
    modules.module_po_optional
),
study_program_agg AS (
  SELECT
    relation.module,
    jsonb_agg(DISTINCT jsonb_build_object('studyProgram', jsonb_build_object('id', active.sp_id, 'deLabel', active.sp_de_label, 'enLabel', active.sp_en_label, 'abbreviation', active.sp_abbrev, 'po', jsonb_build_object('id', active.po_id, 'version', active.po_version), 'degree', jsonb_build_object('id', active.degree_id, 'deLabel', active.degree_de_label, 'deDesc', active.degree_de_desc, 'enLabel', active.degree_en_label, 'enDesc', active.degree_en_desc), 'specialization', CASE WHEN active.spec_id IS NOT NULL THEN
            jsonb_build_object('id', active.spec_id, 'deLabel', active.spec_label, 'enLabel', active.spec_label)
          END), 'mandatory', relation.mandatory, 'recommendedSemester', relation.recommended_semester)) AS "studyProgram"
  FROM
    relation
    JOIN core.study_program_view_currently_active active ON active.po_id = relation.po
      AND (relation.specialization IS NULL
        OR active.spec_id = relation.specialization)
  GROUP BY
    relation.module
)
SELECT
  module.id,
  module.title,
  module.abbrev,
  module.ects,
  module.status,
  management."moduleManagement",
  study_program_agg."studyProgram"
FROM
  modules.module
  JOIN management ON management.module = module.id
  JOIN study_program_agg ON study_program_agg.module = module.id;

