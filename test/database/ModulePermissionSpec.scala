package database

import java.util.UUID

import database.MyPostgresProfile.api.*
import play.api.libs.json.Json

final class ModulePermissionSpec extends ExamFixtures {
  protected def idPrefix = 61

  test("an unknown user has no privileges, editable modules or reviews") {
    val result = TestDb.runSync(
      sql"""SELECT to_jsonb(t.*)::text FROM modules.get_user_info('__no_user__', '__no_user__') t""".as[String]
    )
    result.map(Json.parse) shouldBe Seq(
      Json.obj(
        "has_director_privileges"      -> false,
        "has_module_review_privileges" -> false,
        "has_modules_to_edit"          -> false,
        "rejected_reviews"             -> 0,
        "reviews_to_approve"           -> 0
      )
    )
  }

  test("user info counts pending drafts once across roles and rejected reviews only for editable modules") {
    val pending            = id(4).toString
    val rejected           = id(5).toString
    val (reviewer, editor) = rollback(
      for {
        _ <- sqlu"""INSERT INTO core.identity (id, title, is_active, kind, campus_id) VALUES
                    ('test_reviewer', '', true, 'person', 'campus_reviewer'),
                    ('test_editor', '', true, 'person', 'campus_editor')"""
        _ <- sqlu"""INSERT INTO core.study_program (id, de_label, en_label, degree)
                    SELECT 'test_program', 'Test', 'Test', id FROM core.degree ORDER BY id LIMIT 1"""
        _ <- sqlu"""INSERT INTO core.study_program_person (person, study_program, role) VALUES
                    ('test_reviewer', 'test_program', 'pav'), ('test_reviewer', 'test_program', 'sgl')"""
        _ <- sqlu"""INSERT INTO modules.module_draft
                      (module, module_title, module_abbrev, author, branch, source, module_json,
                       module_print, keys_to_be_reviewed, modified_keys, last_modified)
                    SELECT id, 'Test', 'T', 'test_reviewer', id::text, 'added', '{}', '', '', '', now()
                    FROM (VALUES ($pending::uuid), ($rejected::uuid)) drafts(id)"""
        _ <- sqlu"""INSERT INTO modules.module_update_permission (module, campus_id, kind)
                    VALUES ($rejected::uuid, 'campus_editor', 'granted')"""
        _ <- sqlu"""INSERT INTO modules.module_review (id, module_draft, role, status, study_program) VALUES
                    (gen_random_uuid(), $pending::uuid, 'pav', 'pending', 'test_program'),
                    (gen_random_uuid(), $pending::uuid, 'sgl', 'pending', 'test_program'),
                    (gen_random_uuid(), $rejected::uuid, 'pav', 'rejected', 'test_program')"""
        reviewer <- sql"SELECT * FROM modules.get_user_info('test_reviewer', 'campus_reviewer')"
          .as[(Boolean, Boolean, Boolean, Int, Int)]
        editor <- sql"SELECT * FROM modules.get_user_info('test_editor', 'campus_editor')"
          .as[(Boolean, Boolean, Boolean, Int, Int)]
      } yield (reviewer, editor)
    )
    reviewer shouldBe Seq((true, true, false, 0, 1))
    editor shouldBe Seq((false, false, true, 1, 0))
  }

  private def granted(module: UUID) =
    sql"SELECT modules.get_users_with_granted_permissions_from_module(${module.toString}::uuid)"
      .as[String]
      .head
      .map(Json.parse)

  test("a missing module has no granted editors") {
    TestDb.runSync(granted(id(1))) shouldBe Json.arr()
  }

  test("granted editors exclude inherited permissions and grants for other modules") {
    val module = id(2).toString
    val other  = id(3).toString
    val result = rollback(
      for {
        _ <- sqlu"""INSERT INTO core.identity (id, title, is_active, kind, campus_id) VALUES
                    ('test_granted', '', true, 'person', 'campus_granted'),
                    ('test_inherited', '', true, 'person', 'campus_inherited')"""
        _ <- sqlu"""INSERT INTO modules.module_update_permission (module, campus_id, kind) VALUES
                    ($module::uuid, 'campus_granted', 'granted'),
                    ($module::uuid, 'campus_inherited', 'inherited'),
                    ($other::uuid, 'campus_inherited', 'granted')"""
        editors <- granted(id(2))
      } yield editors
    )
    result shouldBe Json.arr("test_granted")
  }
}
