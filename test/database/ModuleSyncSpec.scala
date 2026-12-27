package database

import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID

import scala.concurrent.duration.DurationInt
import scala.concurrent.Await
import scala.concurrent.ExecutionContext

import cats.data.NonEmptyList
import database.repo.ModuleRepository
import database.MyPostgresProfile.api.*
import database.MyPostgresProfile.MyAPI.setUUIDArray
import models.*
import models.core.*
import models.core.ExamPhases.ExamPhase
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import parsing.types.*

final class ModuleSyncSpec extends AnyFunSuite with Matchers {
  test("overlapping syncs reconcile the displaced child and allow moving the remaining child to a new parent") {
    val repo     = ModuleRepository(TestDb.databaseConfigProvider, ExecutionContext.global)
    val first    = UUID.randomUUID()
    val second   = UUID.randomUUID()
    val children = List(UUID.randomUUID(), UUID.randomUUID())
    val ids      = first :: second :: children
    val person   = Identity.Unknown(TestDb.runSync(sql"select id from core.identity limit 1".as[String].head), "")
    val po       = PO("sync-spec", 1, "", LocalDate.now(), None, 30)
    val content  = ModuleContent("", "", "", "", "")
    val people   = NonEmptyList.one[Identity](person)

    def entry(id: UUID, child: Option[UUID] = None, active: Boolean = true) = {
      val assignment = ModulePOMandatory(po, None, List(1), None)
      val metadata   = Metadata(
        id,
        id.toString,
        "M",
        ModuleType(if children.contains(id) then "module" else "generic_module", "", ""),
        child.map(c => ModuleRelation(NonEmptyList.one(ModuleCore(c, "", "")))),
        5,
        ModuleLanguage("de", "", ""),
        1,
        Season("ws", "", ""),
        ModuleResponsibilities(people, people),
        ModuleAssessmentMethods(Nil),
        Examiner(person, person),
        NonEmptyList.one(ExamPhase.none),
        ModuleWorkload(1, 0, 0, 0, 0, 0),
        ModulePrerequisites(None, None),
        ModuleStatus(if active then "active" else "inactive", "", ""),
        ModuleLocation("gm", "", ""),
        ModulePOs(child.toList.map(_ => assignment), Nil),
        None,
        None,
        None
      )
      Module(metadata, content, content) -> LocalDateTime.now()
    }

    def matching(active: Boolean) =
      Await.result(repo.allFromPO(Specialization("spec", "", "", po.id), active), 30.seconds).flatMap(_._1.id).toSet

    TestDb.runSync(sqlu"""insert into core.po (id, study_program, version, date_from)
                           select ${po.id}, id, 1, current_date from core.study_program order by id limit 1""")
    try {

      /** Blocks the row locks of both syncs, but not their reads of the existing children. */
      overlapping("lock table modules.module in exclusive mode")(
        children.map(c => repo.createOrUpdateMany(Seq(entry(first, Some(c)), entry(c))))
      )
      val child = Await.result(repo.get(first), 30.seconds).head._1.metadata.moduleRelation.get.children.head
      matching(true) shouldBe Set(first, child)
      val displaced = children.filterNot(_ == child).map(_.toString)
      TestDb.runSync(
        sql"select module::text from exams.exam_module where module = any($ids::uuid[])".as[String]
      ) shouldBe displaced
      TestDb.runSync(
        sql"select module::text from courses.course_module where module = any($ids::uuid[])".as[String]
      ) shouldBe displaced

      Await.result(repo.createOrUpdateMany(Seq(entry(second, Some(child), active = false), entry(first))), 30.seconds)
      matching(true) shouldBe empty
      matching(false) shouldBe Set(second, child)
      Await.result(repo.get(first), 30.seconds).head._1.metadata.moduleRelation shouldBe None
    } finally
      TestDb.runSync(
        DBIO
          .seq(
            repo.deleteDependencies(ids),
            sqlu"delete from exams.exam where id in (select exam from exams.exam_module where module = any($ids::uuid[]))",
            sqlu"delete from courses.course where id in (select course from courses.course_module where module = any($ids::uuid[]))",
            repo.tableQuery.filter(_.id.inSet(ids)).delete,
            sqlu"delete from core.po where id = ${po.id}"
          )
          .transactionally
      )
  }
}
