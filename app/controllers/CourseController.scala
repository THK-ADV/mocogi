package controllers

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import auth.AuthorizationAction
import controllers.actions.UserRequest
import controllers.actions.UserResolveAction
import database.repo.CourseRepository
import database.repo.PermissionRepository
import permission.SchedulePlanningCheck
import play.api.libs.json.Json
import play.api.libs.json.Reads
import play.api.mvc.*
import security.ClientErrorResponse

@Singleton
final class CourseController @Inject() (
    cc: ControllerComponents,
    repo: CourseRepository,
    auth: AuthorizationAction,
    val permissionRepository: PermissionRepository,
    val clientErrors: ClientErrorResponse,
    implicit val ctx: ExecutionContext
) extends AbstractController(cc)
    with UserResolveAction
    with SchedulePlanningCheck {

  import CourseController.*

  def all() =
    auth.andThen(resolveUser).andThen(canUpdatePlanDraft).async((_: UserRequest[AnyContent]) => repo.all().map(Ok(_)))

  def create() =
    auth(parse.json[CourseInput]).andThen(resolveUser).andThen(canUpdatePlanDraft).async {
      (r: UserRequest[CourseInput]) =>
        val c = r.body
        validated(c)((name, abbrev) => repo.create(name, abbrev, c.phase, c.modules.toSet).map(Created(_)))
    }

  def update(id: UUID) =
    auth(parse.json[CourseInput]).andThen(resolveUser).andThen(canUpdatePlanDraft).async {
      (r: UserRequest[CourseInput]) =>
        val c = r.body
        validated(c)((name, abbrev) =>
          repo.update(id, name, abbrev, c.phase, c.modules.toSet).map(_.fold(notFound(id))(Ok(_)))
        )
    }

  def delete(id: UUID) =
    auth.andThen(resolveUser).andThen(canUpdatePlanDraft).async { (_: UserRequest[AnyContent]) =>
      repo.delete(id).map(if _ then NoContent else notFound(id))
    }

  def merge() =
    auth(parse.json[CourseMerge]).andThen(resolveUser).andThen(canUpdatePlanDraft).async {
      (r: UserRequest[CourseMerge]) =>
        val m = r.body
        if m.sources.isEmpty || m.sources.contains(m.target) then
          Future.successful(badRequest("sources must not be empty or contain the target"))
        else
          fields(m.name, m.abbrev, m.phase).fold(
            e => Future.successful(badRequest(e)),
            (name, abbrev) =>
              repo
                .merge(m.target, m.sources.toSet, name, abbrev, m.phase)
                .map(if _ then NoContent else NotFound(Json.obj("message" -> "course not found")))
          )
    }

  /** Calls `f` with the trimmed name and abbreviation of a valid input. */
  private def validated(c: CourseInput)(f: (String, String) => Future[Result]): Future[Result] =
    if c.modules.isEmpty then Future.successful(badRequest("modules must not be empty"))
    else
      fields(c.name, c.abbrev, c.phase).fold(
        e => Future.successful(badRequest(e)),
        (name, abbrev) => f(name, abbrev).recover { case e: IllegalArgumentException => badRequest(e.getMessage) }
      )

  private def badRequest(message: String) = BadRequest(Json.obj("message" -> message))

  private def notFound(id: UUID) = NotFound(Json.obj("message" -> s"course $id not found"))
}

object CourseController {
  final case class CourseInput(name: String, abbrev: String, phase: String, modules: List[UUID])

  final case class CourseMerge(target: UUID, sources: List[UUID], name: String, abbrev: String, phase: String)

  given Reads[CourseInput] = Json.reads

  given Reads[CourseMerge] = Json.reads

  private val phases = Set("first_half", "second_half", "full")

  /** Returns the trimmed name and abbreviation, which must be non-empty and single-line, if the phase is known. */
  def fields(name: String, abbrev: String, phase: String): Either[String, (String, String)] =
    if !phases.contains(phase) then Left(s"phase must be one of ${phases.mkString(", ")}")
    else
      for {
        n <- singleLine("name", name)
        a <- singleLine("abbrev", abbrev)
      } yield (n, a)

  private def singleLine(field: String, raw: String): Either[String, String] = {
    val trimmed = raw.trim
    Either.cond(
      trimmed.nonEmpty && !trimmed.exists(c => c == '\n' || c == '\r'),
      trimmed,
      s"$field must be a non-empty single-line string"
    )
  }
}
