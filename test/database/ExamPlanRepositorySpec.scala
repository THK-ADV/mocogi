package database

import java.time.Instant
import java.util.UUID

import scala.concurrent.duration.DurationInt
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import database.repo.ExamPlanRepository
import database.MyPostgresProfile.api.*
import models.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll

/** Integration tests of closing [[ExamPlanRepository]] plans on committed rows, deleting the created plan again. */
final class ExamPlanRepositorySpec extends AnyFunSuite with Matchers with BeforeAndAfterAll {

  private given ExecutionContext = ExecutionContext.global

  private lazy val repository = ExamPlanRepository(TestDb.databaseConfigProvider, summon)

  private val semester = "wise_2095"
  private val start    = Instant.parse("2096-02-02T09:00:00Z")
  private val end      = Instant.parse("2096-02-02T11:00:00Z")

  override def beforeAll(): Unit = TestDb.start()

  private def await[A](future: Future[A]): A = Await.result(future, 30.seconds)

  private def conflict(write: => Future[Any]): String =
    intercept[ExamPlanRepository.ConflictException](await(write)).getMessage

  test("a plan closes only without unpublished changes and then rejects every write, but stays readable") {
    val exam        = TestDb.runSync(sql"SELECT id::text FROM exams.exam ORDER BY id LIMIT 1".as[String].head)
    val appointment = ExamEntryCreate(UUID.fromString(exam), "written-exam", start, end, None)
    val plan        = await(repository.create(ExamPlanProtocol(semester, "sose_1")))
    try {
      an[IllegalArgumentException] should be thrownBy await(repository.create(ExamPlanProtocol(semester, "sose_1")))
      await(repository.poolConfig(plan.id)).phases shouldBe List("sose_1")
      val entry = (await(repository.createEntries(plan.id, List(appointment))) \ 0 \ "id").as[UUID]

      conflict(repository.close(plan.id)) shouldBe "an exam plan with unpublished changes cannot be closed"
      await(repository.publish(plan.id))
      conflict(repository.delete(plan.id)) shouldBe "a published exam plan cannot be deleted"
      await(repository.close(plan.id))

      val writes = List[() => Future[Any]](
        () => repository.setPoolConfig(plan.id, ExamPoolConfig()),
        () => repository.createEntries(plan.id, List(appointment)),
        () => repository.updateEntry(plan.id, entry, ExamEntryUpdate(start, end, Some(10), Some("written-exam"))),
        () => repository.setRooms(plan.id, entry, Nil),
        () => repository.assignInvigilators(plan.id, Set.empty),
        () => repository.deleteEntry(plan.id, entry),
        () => repository.publish(plan.id),
        () => repository.close(plan.id),
        () => repository.delete(plan.id)
      )
      writes.foreach(write => conflict(write()) shouldBe "exam plan is closed")

      val (closed, _, changes) = await(repository.get(plan.id)).get
      closed.closedAt should not be empty
      changes shouldBe false
      (await(repository.drafts(plan.id, None)) \ 0 \ "id").as[UUID] shouldBe entry
    } finally
      TestDb.runSync(
        sqlu"DELETE FROM exams.exam_entry WHERE source_plan = ${plan.id.toString}::uuid" >>
          sqlu"DELETE FROM exams.exam_plan WHERE id = ${plan.id.toString}::uuid"
      )
  }
}
