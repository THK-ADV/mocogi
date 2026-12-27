package database

import java.util.UUID

import scala.concurrent.duration.DurationInt
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Random

import auth.CampusId
import database.repo.ModuleUpdatePermissionRepository
import database.repo.PermissionRepository
import database.MyPostgresProfile.api.*
import models.ModuleUpdatePermissionType.Granted
import models.ModuleUpdatePermissionType.Inherited
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import permission.PermissionType.*
import permission.Permissions

final class PermissionRepositorySpec extends AnyFunSuite with Matchers {
  private def await[A](future: Future[A]): A = Await.result(future, 30.seconds)

  test("resolve roles, teaching units and explicit grants, preserving empty contexts and admin precedence") {
    val repo        = PermissionRepository(TestDb.databaseConfigProvider, ExecutionContext.global)
    val user        = CampusId("permission-spec")
    def permissions = await(repo.all(user)).get._2

    TestDb.runSync(
      DBIO
        .seq(
          sqlu"""insert into core.identity (id, title, is_active, kind, campus_id)
             values ('permission-spec', '', true, 'person', 'permission-spec')""",
          sqlu"""insert into core.study_program (id, de_label, en_label, degree)
             select 'permission-spec', '', '', id from core.degree order by id limit 1""",
          sqlu"""insert into core.po (id, study_program, version, date_from, date_to) values
             ('inf_current', 'permission-spec', 1, '2000-01-01', null),
             ('ing_current', 'permission-spec', 2, '2000-01-01', null),
             ('inf_old', 'permission-spec', 3, '2000-01-01', '2001-01-01')""",
          sqlu"""insert into core.study_program_person (person, study_program, role) values
             ('permission-spec', 'permission-spec', 'pav'), ('permission-spec', 'permission-spec', 'sgl')""",
          sqlu"""insert into modules.permission (person, type, context) values
             ('permission-spec', 'module', array['inf_old']),
             ('permission-spec', 'schedule-planning', array['inf', 'explicit']),
             ('permission-spec', 'exam-planning', array['ing']),
             ('permission-spec', 'schedule-booking', null)"""
        )
        .transactionally
    )
    try {
      val resolved = permissions
      resolved.modulePermissions shouldBe Some(Set("inf_current", "ing_current", "inf_old"))
      resolved.get(ArtifactsCreate) shouldBe Some(Set("inf_current", "ing_current"))
      resolved.get(ArtifactsPreview) shouldBe Some(Set("inf_current", "ing_current"))
      resolved.get(ScheduleBooking) shouldBe Some(Set.empty)
      (resolved.get(SchedulePlanning).get should contain).allOf("inf_current", "explicit")
      resolved.get(SchedulePlanning).get should contain noneOf ("inf_old", "ing_current")
      resolved.get(ExamPlanning).get should contain("ing_current")
      resolved.get(ExamPlanning).get should not contain "inf_current"
      TestDb.runSync(
        sqlu"update core.study_program_person set role = 'PAV' where person = 'permission-spec' and role = 'pav'"
      )
      val nonCanonical = permissions
      nonCanonical.modulePermissions shouldBe Some(Set("inf_old"))
      nonCanonical.get(ArtifactsCreate) shouldBe resolved.get(ArtifactsCreate)
      TestDb.runSync(sqlu"insert into modules.permission (person, type) values ('permission-spec', 'admin')")
      val admin = permissions
      val pos   = admin.get(Admin).get
      (pos should contain).allOf("inf_current", "ing_current")
      pos should not contain "inf_old"
      admin shouldBe Permissions(Map(Admin -> pos))
    } finally
      TestDb.runSync(
        DBIO
          .seq(
            sqlu"delete from modules.permission where person = 'permission-spec'",
            sqlu"delete from core.study_program_person where person = 'permission-spec'",
            sqlu"delete from core.po where study_program = 'permission-spec'",
            sqlu"delete from core.study_program where id = 'permission-spec'",
            sqlu"delete from core.identity where id = 'permission-spec'"
          )
          .transactionally
      )
  }

  test("concurrent replacements of a module keep only the permissions of the last one") {
    val repo   = ModuleUpdatePermissionRepository(TestDb.databaseConfigProvider, ExecutionContext.global)
    val module = UUID.randomUUID()

    try {
      await(repo.replace(Seq(module -> Seq(CampusId("old"))), Granted))
      overlapping(s"select from modules.module_update_permission where module = '$module' for update")(
        Seq("a", "b").map(id => repo.replace(Seq(module -> Seq(CampusId(id))), Granted))
      )
      TestDb.runSync(
        sql"select count(*) from modules.module_update_permission where module = ${module.toString}::uuid".as[Int].head
      ) shouldBe 1
    } finally
      TestDb.runSync(
        sqlu"delete from modules.module_update_permission where module = ${module.toString}::uuid"
      )
  }

  test("replacement moves overlapping permissions, clears only the requested kind and rolls back failed inserts") {
    val repo           = ModuleUpdatePermissionRepository(TestDb.databaseConfigProvider, ExecutionContext.global)
    val first          = UUID.randomUUID()
    val second         = UUID.randomUUID()
    val a              = CampusId("a")
    val b              = CampusId("b")
    def rows(id: UUID) =
      TestDb
        .runSync(
          sql"select campus_id, kind from modules.module_update_permission where module = ${id.toString}::uuid"
            .as[(String, String)]
        )
        .toSet

    try {
      await(repo.replace(Seq(first -> Seq(a, b)), Granted))
      await(repo.replace(Seq(first -> Seq(b, b), second -> Seq(a)), Inherited))
      rows(first) shouldBe Set("a" -> "granted", "b" -> "inherited")
      rows(second) shouldBe Set("a" -> "inherited")

      /** Exceeds the size limit of an index entry, which fails the insert after the delete. */
      val invalid = CampusId(Random(0).alphanumeric.take(10000).mkString)
      intercept[java.sql.SQLException] {
        await(repo.replace(Seq(first -> Seq(a), second -> Seq(invalid)), Inherited))
      }
      rows(first) shouldBe Set("a" -> "granted", "b" -> "inherited")
      rows(second) shouldBe Set("a" -> "inherited")

      await(repo.replace(Seq(first -> Seq.empty), Inherited))
      rows(first) shouldBe Set("a" -> "granted")
      rows(second) shouldBe Set("a" -> "inherited")
    } finally
      TestDb.runSync(
        sqlu"""delete from modules.module_update_permission
             where module in (${first.toString}::uuid, ${second.toString}::uuid)"""
      )
  }
}
