package database

import database.MyPostgresProfile.api.*

/** The PO list uses the latest draft. Permissions also consider the published PO. */
final class ModulePoMembershipSpec extends ExamFixtures {
  protected def idPrefix = 37

  private val published = id(1).toString
  private val created   = id(2).toString

  test("PO ids match exactly in drafts and resolve specializations for newly created modules") {
    val result = rollback(for {
      _ <- insertPo("audit_1")
      _ <- insertPo("audit_10")
      _ <- sqlu"""INSERT INTO core.specialization (id, po, label, abbreviation)
                  VALUES ('audit_spec', 'audit_10', 'Spec', 'S')"""
      _ <- insertModule(id(1), "Fixture")
      _ <- mandatory(id(1), "audit_1", Nil)
      _ <- sqlu"""INSERT INTO modules.module_draft
                    (module, module_title, module_abbrev, author, branch, source, module_json,
                     module_print, keys_to_be_reviewed, modified_keys, last_modified)
                  SELECT $published::uuid, 'Draft', 'D', id, 'b', 's',
                         '{"metadata":{"po":{"optional":[{"po":"audit_10"}]}}}', '', '', '', now()
                  FROM core.identity LIMIT 1"""
      _ <- sqlu"""INSERT INTO modules.created_module_in_draft
                  VALUES ($created::uuid, 'New', 'N', '{}', 5, 'module', '{audit_spec}', '{}')"""
      matches <- sql"""SELECT po, modules.module_of_po($published::uuid, ARRAY[po]),
                            modules.module_of_po($created::uuid, ARRAY[po]),
                            jsonb_array_length(modules.get_modules_for_po(ARRAY[po]))
                       FROM unnest(ARRAY['audit_1', 'audit_10', 'audit_%']) po""".as[(String, Boolean, Boolean, Int)]
    } yield matches)

    result.toSet shouldBe Set(
      ("audit_1", true, false, 0),
      ("audit_10", true, true, 2),
      ("audit_%", false, false, 0)
    )
  }
}
