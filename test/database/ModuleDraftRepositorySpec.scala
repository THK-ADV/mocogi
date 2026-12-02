package database

import java.time.LocalDateTime
import java.util.UUID

import scala.concurrent.duration.DurationInt
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import database.repo.ModuleDraftRepository
import database.MyPostgresProfile.api.*
import git.*
import git.MergeRequestStatus.Closed
import git.MergeRequestStatus.Open
import models.ModuleDraft
import models.ModuleDraftSource
import org.postgresql.util.PSQLException
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll
import play.api.db.slick.DatabaseConfigProvider
import play.api.libs.json.Json
import service.pipeline.Print
import slick.basic.BasicProfile
import slick.basic.DatabaseConfig

/** Integration tests of [[ModuleDraftRepository.updateDraft]] on committed rows, which each test deletes again. */
final class ModuleDraftRepositorySpec extends AnyFunSuite with Matchers with BeforeAndAfterAll {

  private given ExecutionContext = ExecutionContext.global

  private val moduleId     = UUID.fromString("00000000-0020-4000-8000-000000000001")
  private val mergeRequest = MergeRequestId(1)
  private val commit       = CommitId("b" * 40)

  private lazy val repository = ModuleDraftRepository(databaseConfigProvider, summon)

  override def beforeAll(): Unit = TestDb.start()

  private lazy val migrated = TestDb.runSync(
    sql"""SELECT NOT EXISTS (
            SELECT FROM information_schema.columns
            WHERE table_schema = 'modules' AND table_name = 'module_draft' AND column_name = 'module_json_validated'
          )""".as[Boolean].head
  )

  /** Runs `test` on a committed draft with an open merge request and deletes the draft afterwards. */
  private def withDraft(test: => Unit): Unit = {
    assume(migrated, "the test database lacks evolution 20")
    val author = TestDb.runSync(sql"SELECT id FROM core.identity ORDER BY id LIMIT 1".as[String].head)
    await(
      repository.create(
        ModuleDraft(
          moduleId,
          "Old",
          "O",
          author,
          Branch(moduleId.toString),
          ModuleDraftSource.Modified,
          Json.obj("title" -> "Old"),
          Print("old"),
          Set("metadata.ects"),
          Set("metadata.ects"),
          Some(CommitId("a" * 40)),
          Some(mergeRequest -> Open),
          LocalDateTime.now()
        )
      )
    )
    try test
    finally await(repository.delete(moduleId))
  }

  private def updateDraft() =
    repository.updateDraft(
      moduleId,
      "New",
      "N",
      Json.obj("title" -> "New"),
      Print("new"),
      Set("metadata.title"),
      Set("metadata.title", "metadata.ects"),
      commit
    )

  Seq(Open -> Some(mergeRequest -> Open), Closed -> None).foreach { (status, expected) =>
    val action = if expected.isDefined then "keeps" else "clears"
    test(s"updateDraft saves a revision of a draft read as open and $action its merge request that is now $status") {
      withDraft {
        val cached = await(repository.getByModule(moduleId))
        await(repository.updateMergeRequestStatus(moduleId, status))
        await(updateDraft())

        val saved = await(repository.getByModule(moduleId))
        cached.mergeRequestStatus shouldBe Some(Open)
        saved shouldBe cached.copy(
          moduleTitle = "New",
          moduleAbbrev = "N",
          moduleJson = Json.obj("title" -> "New"),
          print = Print("new"),
          keysToBeReviewed = Set("metadata.title"),
          modifiedKeys = Set("metadata.title", "metadata.ects"),
          lastCommit = Some(commit),
          mergeRequest = expected,
          lastModified = saved.lastModified
        )
        saved.lastModified.isAfter(cached.lastModified) shouldBe true
      }
    }
  }

  test("updateDraft keeps the previous revision if clearing the closed merge request fails") {
    withDraft {
      await(repository.updateMergeRequestStatus(moduleId, Closed))
      val previous = await(repository.getByModule(moduleId))
      TestDb.runSync(
        DBIO.seq(
          sqlu"""CREATE FUNCTION modules.module_draft_spec_fail() RETURNS trigger LANGUAGE plpgsql
                 AS 'BEGIN RAISE EXCEPTION ''merge request cleared''; END'""",
          sqlu"""CREATE TRIGGER module_draft_spec_fail BEFORE UPDATE OF merge_request_id ON modules.module_draft
                 FOR EACH ROW WHEN (OLD.module = '#${moduleId.toString}' AND NEW.merge_request_id IS NULL)
                 EXECUTE FUNCTION modules.module_draft_spec_fail()"""
        )
      )
      try a[PSQLException] should be thrownBy await(updateDraft())
      finally
        TestDb.runSync(
          DBIO.seq(
            sqlu"DROP TRIGGER module_draft_spec_fail ON modules.module_draft",
            sqlu"DROP FUNCTION modules.module_draft_spec_fail()"
          )
        )

      await(repository.getByModule(moduleId)) shouldBe previous
    }
  }

  private def await[A](future: Future[A]): A = Await.result(future, 30.seconds)

  private lazy val databaseConfigProvider = new DatabaseConfigProvider {
    override def get[P <: BasicProfile]: DatabaseConfig[P] = databaseConfig.asInstanceOf[DatabaseConfig[P]]
  }

  private lazy val databaseConfig = new DatabaseConfig[MyPostgresProfile.type] {
    override val profile: MyPostgresProfile.type = MyPostgresProfile
    override val db: profile.backend.Database    = TestDb.db
    override val config: Config                  = ConfigFactory.empty()
    override val profileName: String             = MyPostgresProfile.getClass.getName.stripSuffix("$")
    override val profileIsObject: Boolean        = true
  }
}
