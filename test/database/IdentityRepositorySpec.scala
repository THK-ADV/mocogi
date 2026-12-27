package database

import scala.concurrent.duration.DurationInt
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import database.repo.core.IdentityRepository
import database.MyPostgresProfile.api.*
import models.core.Identity.Person
import models.EmploymentType
import org.apache.pekko.actor.Actor
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.actor.Props
import org.apache.pekko.actor.Status
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll

/** Integration tests of the profile images in [[IdentityRepository]] on committed rows, which are deleted again. */
final class IdentityRepositorySpec extends AnyFunSuite with Matchers with BeforeAndAfterAll {

  private given ExecutionContext = ExecutionContext.global

  private val system       = ActorSystem("identity-repository-spec")
  private val imageUpdater = system.actorOf(Props(new Actor {
    def receive = _ => sender() ! Status.Failure(new Exception("HTTP error fetching URL"))
  }))
  private lazy val repository = IdentityRepository(TestDb.databaseConfigProvider, () => imageUpdater, summon)

  override def beforeAll(): Unit = TestDb.start()

  override def afterAll(): Unit = await(system.terminate())

  test("creating and updating a person succeed if the image cannot be updated") {
    val person =
      Person("image-spec", "L", "F", "", Nil, "is", None, true, EmploymentType.Unknown, Some("http://localhost/404"))
    try {
      await(repository.create(person)) shouldBe person
      await(repository.update(person.id, person.copy(title = "Dr."))) shouldBe 1
    } finally TestDb.runSync(sqlu"DELETE FROM core.identity WHERE id = ${person.id}")
  }

  private def await[A](future: Future[A]): A = Await.result(future, 30.seconds)
}
