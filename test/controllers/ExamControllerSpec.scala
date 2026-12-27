package controllers

import java.util.UUID

import scala.concurrent.Future

import auth.CampusId
import database.repo.ExamRepository
import org.mockito.Mockito.*
import permission.Permissions
import play.api.inject.bind
import play.api.inject.guice.GuiceableModule
import play.api.libs.json.*
import play.api.test.FakeRequest
import play.api.test.Helpers.*
import service.ModuleUpdatePermissionService

final class ExamControllerSpec extends AuthenticatedControllerSpec(Set.empty) {

  private val repo        = mock[ExamRepository]
  private val modulePerms = mock[ModuleUpdatePermissionService]
  private val moduleId    = UUID.fromString("00000000-0000-0000-0000-000000000001")
  private val url         = s"/modules/$moduleId/exams"

  protected override def bindings: Seq[GuiceableModule] =
    Seq(
      bind[ExamRepository].toInstance(repo),
      bind[ModuleUpdatePermissionService].toInstance(modulePerms)
    )

  protected override def beforeEach(): Unit = {
    super.beforeEach()
    reset(repo, modulePerms)
  }

  private def get() = route(app, FakeRequest(GET, url).withHeaders(AUTHORIZATION -> "Bearer test")).get

  test("GET returns the module exams as read") {
    val json = Json.obj("title" -> "Analysis", "hasOwnExams" -> true, "exams" -> Json.arr())
    when(repo.moduleExams(moduleId)).thenReturn(Future.successful(Some(json)))

    contentAsJson(get()) shouldBe json
  }

  test("GET on an unknown module returns 404") {
    when(repo.moduleExams(moduleId)).thenReturn(Future.successful(None))

    status(get()) shouldBe NOT_FOUND
  }

  for (label, granted, author) <- Seq(("granted permission", true, false), ("authorship", false, true)) do
    test(s"GET allows users without admin rights through $label") {
      when(permissions.all(CampusId("ald"))).thenReturn(Future.successful(Some((person, Permissions(Map.empty)))))
      when(modulePerms.hasPermissionFor(moduleId, CampusId("ald"))).thenReturn(Future.successful(granted))
      when(modulePerms.isAuthorOf(moduleId, person.id)).thenReturn(Future.successful(author))
      when(repo.moduleExams(moduleId)).thenReturn(Future.successful(Some(Json.obj())))

      status(get()) shouldBe OK
    }

  test("GET rejects unauthenticated requests before resolving the user") {
    val response = route(app, FakeRequest(GET, url)).get

    status(response) shouldBe UNAUTHORIZED
    verifyNoInteractions(permissions, repo)
  }

  test("GET rejects users without permission to edit the module") {
    when(permissions.all(CampusId("ald"))).thenReturn(Future.successful(Some((person, Permissions(Map.empty)))))
    when(modulePerms.hasPermissionFor(moduleId, CampusId("ald"))).thenReturn(Future.successful(false))
    when(modulePerms.isAuthorOf(moduleId, person.id)).thenReturn(Future.successful(false))

    status(get()) shouldBe FORBIDDEN
    verifyNoInteractions(repo)
  }
}
