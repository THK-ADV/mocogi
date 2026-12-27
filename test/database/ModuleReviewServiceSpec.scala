package database

import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.UUID

import scala.concurrent.duration.DurationInt
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.jdk.CollectionConverters.*
import scala.util.Using

import com.sun.net.httpserver.HttpServer
import database.repo.core.StudyProgramDirectorsRepository
import database.repo.core.StudyProgramPersonRepository
import database.repo.ModuleDraftRepository
import database.repo.ModuleReviewRepository
import database.view.StudyProgramViewRepository
import database.MyPostgresProfile.api.*
import git.*
import git.api.GitApiConfig
import git.api.GitApiException
import git.api.GitMergeRequestService
import models.*
import models.core.Identity
import models.ModuleReviewStatus.Approved
import models.ModuleReviewStatus.Pending
import models.ModuleReviewStatus.Rejected
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll
import permission.Permissions
import play.api.libs.json.Json
import play.api.libs.ws.WSClient
import play.api.test.WsTestClient
import service.pipeline.Print
import service.ModuleReviewService

/** Review decisions on committed rows, which each test deletes again, against a local GitLab which may fail. */
final class ModuleReviewServiceSpec extends AnyFunSuite with Matchers with BeforeAndAfterAll {

  private given ExecutionContext = ExecutionContext.global

  private val moduleId = UUID.fromString("00000000-0020-4000-8000-000000000002")
  private val mr       = MergeRequestId(2)
  private val reviewer =
    Identity.Person("review-spec", "L", "F", "", Nil, "rs", Some("rs"), true, EmploymentType.Unknown, None)
  private val otherReviewer = reviewer.copy(id = "review-spec-other")

  override def beforeAll(): Unit = TestDb.start()

  /** GitLab on a local port. Records the actions on the merge request and answers 503 to those in `failing`. */
  private class FakeGitLab extends AutoCloseable {
    val actions                         = ConcurrentLinkedQueue[String]()
    @volatile var failing               = Set.empty[String]
    @volatile var onApprove: () => Unit = () => ()
    private val server                  = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress, 0), 0)
    private val success                 = Map("approve" -> 201, "notes" -> 201, "close" -> 200)

    server.createContext(
      "/",
      exchange => {
        val uri    = exchange.getRequestURI
        val action = if uri.getQuery == "state_event=close" then "close" else uri.getPath.split('/').last
        if action == "approve" then onApprove()
        actions.add(action)
        exchange.sendResponseHeaders(if failing(action) then 503 else success(action), 2)
        exchange.getResponseBody.write("{}".getBytes)
        exchange.close()
      }
    )
    server.start()

    val url = s"http://${server.getAddress.getHostString}:${server.getAddress.getPort}"

    def count(action: String): Int = actions.asScala.count(_ == action)

    override def close(): Unit = server.stop(0)
  }

  private class Fixture(val gitlab: FakeGitLab, ws: WSClient) {
    private val config = TestDb.databaseConfigProvider

    val drafts  = ModuleDraftRepository(config, summon)
    val reviews = ModuleReviewRepository(
      config,
      StudyProgramPersonRepository(config, StudyProgramViewRepository(config, summon), summon),
      summon
    )
    val service = ModuleReviewService(
      drafts,
      reviews,
      StudyProgramDirectorsRepository(config, summon),
      GitMergeRequestService(ws, GitApiConfig("token", gitlab.url, 42), summon),
      GitRepositoryConfig(Branch("main"), Branch("preview"), "modules", "companions"),
      GitReviewConfig("auto-approved", "review-required", "review-bypass"),
      ModuleKeysToReview(Set("metadata.title")),
      summon
    )

    val pav = UUID.randomUUID()
    val sgl = UUID.randomUUID()

    def update(approve: Boolean, ids: UUID*): Future[Unit] =
      service.update(ids.toList, reviewer, approve, Some("comment"))

    def statuses: Map[UUID, ModuleReviewStatus] =
      await(reviews.getAtomicByModule(moduleId)).map(r => r.id -> r.status).toMap

    /** Who decided on the review, when and why */
    def decision(id: UUID) =
      await(reviews.getAtomicByModule(moduleId))
        .collectFirst { case r if r.id == id => (r.respondedBy.map(_.id), r.respondedAt, r.comment) }

    def mergeRequestStatus: Option[MergeRequestStatus] = await(drafts.getByModule(moduleId)).mergeRequestStatus

    def mayDecide(approve: Boolean, ids: UUID*): Boolean = await(service.canDecide(ids.toList, reviewer.id, approve))

    /** Reviews of the draft which are offered to the reviewer */
    def offered: Set[UUID] =
      await(service.moduleReviews(reviewer, Permissions(Map.empty)))
        .filter(r => r.moduleId == moduleId && r.canReview)
        .map(_.reviewId)
        .toSet
  }

  /** Runs `test` on a draft with an open merge request and two pending reviews of the reviewer. */
  private def withReviews(test: Fixture => Unit): Unit = {
    val studyProgram =
      TestDb.runSync(sql"SELECT id FROM core.study_program ORDER BY id LIMIT 1".as[String].head)
    try {
      TestDb.runSync(
        DBIO.seq(
          sqlu"""INSERT INTO core.identity (id, title, is_active, kind, lastname, firstname, abbreviation, campus_id, employment_type)
                 VALUES (${reviewer.id}, '', true, 'person', 'L', 'F', 'rs', 'rs', 'unknown'),
                        (${otherReviewer.id}, '', true, 'person', 'L', 'F', 'rs', 'rs2', 'unknown')""",
          sqlu"""INSERT INTO core.study_program_person (person, study_program, role)
                 VALUES (${reviewer.id}, $studyProgram, 'pav'), (${reviewer.id}, $studyProgram, 'sgl')"""
        )
      )
      Using.resource(FakeGitLab()) { gitlab =>
        WsTestClient.withClient { ws =>
          val f = Fixture(gitlab, ws)
          await(
            f.drafts.create(
              ModuleDraft(
                moduleId,
                "Title",
                "T",
                reviewer.id,
                Branch(moduleId.toString),
                ModuleDraftSource.Modified,
                Json.obj(),
                Print(""),
                Set("metadata.title"),
                Set("metadata.title"),
                Some(CommitId("a" * 40)),
                Some(mr -> MergeRequestStatus.Open),
                LocalDateTime.now()
              )
            )
          )
          TestDb.runSync(
            sqlu"""INSERT INTO modules.module_review (id, module_draft, role, status, study_program)
                   VALUES (${f.pav.toString}::uuid, ${moduleId.toString}::uuid, 'pav', 'pending', $studyProgram),
                          (${f.sgl.toString}::uuid, ${moduleId.toString}::uuid, 'sgl', 'pending', $studyProgram)"""
          )
          test(f)
        }
      }
    } finally
      TestDb.runSync(
        DBIO.seq(
          sqlu"DELETE FROM modules.module_review WHERE module_draft = ${moduleId.toString}::uuid",
          sqlu"DELETE FROM modules.module_draft WHERE module = ${moduleId.toString}::uuid",
          sqlu"DELETE FROM core.study_program_person WHERE person = ${reviewer.id}",
          sqlu"DELETE FROM core.identity WHERE id IN (${reviewer.id}, ${otherReviewer.id})"
        )
      )
  }

  test("the merge request is approved once all approvals are stored, even if commenting fails") {
    withReviews { f =>
      f.gitlab.failing = Set("notes")

      await(f.update(approve = true, f.pav))
      f.gitlab.count("approve") shouldBe 0
      f.offered shouldBe Set(f.sgl)

      var stored = Map.empty[UUID, ModuleReviewStatus]
      f.gitlab.onApprove = () => stored = f.statuses
      await(f.update(approve = true, f.sgl))
      f.gitlab.count("approve") shouldBe 1
      stored shouldBe Map(f.pav -> Approved, f.sgl -> Approved)
      f.mergeRequestStatus shouldBe Some(MergeRequestStatus.Approved)
      f.offered shouldBe Set.empty
    }
  }

  test(
    "a failed approval of the merge request can only be retried with the same decision, and only until it succeeds"
  ) {
    withReviews { f =>
      val ids      = List(f.pav, f.sgl)
      val approved = ids.map(_ -> Approved).toMap

      f.gitlab.failing = Set("approve")
      a[GitApiException] should be thrownBy await(f.update(approve = true, ids*))
      f.statuses shouldBe approved
      f.mergeRequestStatus shouldBe Some(MergeRequestStatus.Open)
      f.offered shouldBe ids.toSet

      f.gitlab.failing = Set.empty
      f.mayDecide(approve = false, ids*) shouldBe false
      an[Exception] should be thrownBy await(f.update(approve = false, ids*))
      f.statuses shouldBe approved
      f.gitlab.count("close") shouldBe 0

      f.mayDecide(approve = true, ids*) shouldBe true
      await(f.update(approve = true, ids*))
      f.mergeRequestStatus shouldBe Some(MergeRequestStatus.Approved)
      f.offered shouldBe Set.empty

      an[Exception] should be thrownBy await(f.update(approve = true, ids*))
      f.gitlab.count("approve") shouldBe 2
    }
  }

  test("a failed close of the merge request can be retried without changing the rejection, which can not be approved") {
    withReviews { f =>
      f.gitlab.failing = Set("close")
      a[GitApiException] should be thrownBy await(f.update(approve = false, f.pav))
      f.offered shouldBe Set(f.pav)
      val rejection = f.decision(f.pav)
      rejection.flatMap(_._1) shouldBe Some(reviewer.id)

      f.gitlab.failing = Set.empty
      f.mayDecide(approve = true, f.pav) shouldBe false
      // the pending review is not approved either
      an[Exception] should be thrownBy await(f.update(approve = true, f.pav, f.sgl))
      f.statuses shouldBe Map(f.pav -> Rejected, f.sgl -> Pending)

      f.mayDecide(approve = false, f.pav) shouldBe true
      await(f.service.update(List(f.pav), otherReviewer, approve = false, Some("other comment")))
      f.decision(f.pav) shouldBe rejection
      f.mergeRequestStatus shouldBe Some(MergeRequestStatus.Closed)
      f.offered shouldBe Set.empty
      f.gitlab.count("approve") shouldBe 0
    }
  }

  private def await[A](future: Future[A]): A = Await.result(future, 30.seconds)
}
