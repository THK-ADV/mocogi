package database

import java.util.UUID

import scala.concurrent.duration.DurationInt
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import database.repo.core.StudyProgramPersonRepository
import database.repo.ModuleReviewRepository
import database.view.StudyProgramViewRepository
import database.MyPostgresProfile.api.*
import models.ModuleReview
import models.ModuleReviewStatus
import models.UniversityRole
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterEach

final class ModuleReviewRepositorySpec extends AnyFunSuite with Matchers with BeforeAndAfterEach {

  private given ExecutionContext = ExecutionContext.global

  private val module = UUID.randomUUID()
  private val person = "review-spec"

  private lazy val repo = {
    val db = TestDb.databaseConfigProvider
    ModuleReviewRepository(db, StudyProgramPersonRepository(db, StudyProgramViewRepository(db, summon), summon), summon)
  }

  private def await[A](future: Future[A]): A = Await.result(future, 30.seconds)

  private def review(role: UniversityRole, status: ModuleReviewStatus): ModuleReview.DB =
    ModuleReview(UUID.randomUUID(), module, role, status, "review-spec", None, None, None)

  override def beforeEach(): Unit =
    TestDb.runSync(
      DBIO
        .seq(
          sqlu"insert into core.identity (id, title, is_active, kind) values ($person, '', true, 'person')",
          sqlu"""insert into core.study_program (id, de_label, en_label, degree)
                 select 'review-spec', '', '', id from core.degree order by id limit 1""",
          sqlu"""insert into core.study_program_person (person, study_program, role)
                 values ($person, 'review-spec', 'pav')""",
          sqlu"""insert into modules.module_draft
                   (module, module_title, module_abbrev, author, branch, source, module_json, module_print,
                    keys_to_be_reviewed, modified_keys, last_modified)
                 values (${module.toString}::uuid, '', '', $person, '', 'added', '{}', '', '', '', now())"""
        )
        .transactionally
    )

  override def afterEach(): Unit =
    TestDb.runSync(
      DBIO
        .seq(
          sqlu"delete from modules.module_review where module_draft = ${module.toString}::uuid",
          sqlu"delete from modules.module_draft where module = ${module.toString}::uuid",
          sqlu"delete from core.study_program_person where person = $person",
          sqlu"delete from core.study_program where id = 'review-spec'",
          sqlu"delete from core.identity where id = $person"
        )
        .transactionally
    )

  test("concurrent review requests leave one set of reviews") {
    overlapping(s"select from modules.module_draft where module = '$module' for update")(
      Seq.fill(2)(repo.replace(module, Seq(review(UniversityRole.PAV, ModuleReviewStatus.Pending))))
    )
    await(repo.getStatusByModule(module)) shouldBe Seq(ModuleReviewStatus.Pending)
  }

  test("a failed replacement keeps the previous reviews") {
    val previous  = review(UniversityRole.PAV, ModuleReviewStatus.Rejected)
    val duplicate = review(UniversityRole.PAV, ModuleReviewStatus.Pending)
    await(repo.replace(module, Seq(previous)))
    intercept[java.sql.SQLException](await(repo.replace(module, Seq(duplicate, duplicate))))
    await(repo.getStatusByModule(module)) shouldBe Seq(ModuleReviewStatus.Rejected)
  }

  test("review access and reminders respect the role and study program of each review") {
    val pending   = review(UniversityRole.PAV, ModuleReviewStatus.Pending)
    val rejected  = review(UniversityRole.SGL, ModuleReviewStatus.Rejected)
    def reminders = await(repo.getAllPending()).filter(_.module.id == module)

    await(repo.replace(module, Seq(pending, rejected)))
    await(repo.moduleId(List(pending.id, rejected.id))) shouldBe module
    await(repo.canDecide(List(pending.id), person, ModuleReviewStatus.Approved)) shouldBe true
    await(repo.canDecide(List(pending.id, pending.id), person, ModuleReviewStatus.Approved)) shouldBe false
    await(repo.canDecide(List(pending.id, rejected.id), person, ModuleReviewStatus.Approved)) shouldBe false
    await(repo.canApproveModule(module, person)) shouldBe true
    await(repo.canApproveModule(module, "missing")) shouldBe false
    await(repo.getAllReviewsForUser(person)).map(r => r._9 -> r._8.isDefined).toSet shouldBe
      Set(pending.id -> true, rejected.id -> false)

    /** The rejection has no active director yet and therefore does not suppress the reminder. */
    reminders.map(_.director.id) shouldBe Seq(person)
    TestDb.runSync(
      sqlu"insert into core.study_program_person (person, study_program, role) values ($person, 'review-spec', 'sgl')"
    )
    reminders shouldBe empty
  }
}
