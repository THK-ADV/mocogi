package service.image

import java.net.InetAddress
import java.net.InetSocketAddress

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import com.sun.net.httpserver.HttpServer
import database.repo.core.IdentityRepository
import models.core.Identity.Person
import models.EmploymentType
import models.PeopleImage
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.actor.Props
import org.apache.pekko.testkit.TestKit
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.mockito.Mockito.when
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.BeforeAndAfterAll
import org.scalatestplus.mockito.MockitoSugar

final class PeopleImageUpdateActorSpec extends AnyFunSuite with MockitoSugar with BeforeAndAfterAll {

  private given ExecutionContext = ExecutionContext.global

  private val system  = ActorSystem("people-image-update-actor-spec")
  private val website = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress, 0), 0)

  override def beforeAll(): Unit = {
    val page = """<div class="profile-bg"><img class="pse-img-bg" src="/image.jpg"></div>""".getBytes
    website.createContext(
      "/",
      exchange => {
        if exchange.getRequestURI.getPath == "/alive" then {
          exchange.getResponseHeaders.add("Content-Type", "text/html")
          exchange.sendResponseHeaders(200, page.length)
          exchange.getResponseBody.write(page)
        } else exchange.sendResponseHeaders(404, -1)
        exchange.close()
      }
    )
    website.start()
  }

  override def afterAll(): Unit = {
    website.stop(0)
    TestKit.shutdownActorSystem(system)
  }

  test("a dead profile page keeps the image of its person and does not stop the update of the others") {
    val repo = mock[IdentityRepository]
    when(repo.allPeople()).thenReturn(Future.successful(Seq(person("dead"), person("alive"))))
    when(repo.replaceImages(any(), any())).thenReturn(Future.successful(Some(1)))

    system.actorOf(Props(PeopleImageUpdateActor(repo, summon))) ! PeopleImageUpdateActor.UpdateAll

    verify(repo, timeout(5000))
      .replaceImages(List(PeopleImage("alive", "https://th-koeln.de/image.jpg")), List("dead"))
  }

  private def person(id: String) = {
    val url = s"http://${website.getAddress.getHostString}:${website.getAddress.getPort}/$id"
    Person(id, id, id, "", Nil, id, None, true, EmploymentType.Unknown, Some(url))
  }
}
