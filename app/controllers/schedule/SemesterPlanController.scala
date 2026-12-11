package controllers.schedule

import java.sql.SQLException
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.duration.*
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Success
import scala.util.Try

import auth.AuthorizationAction
import controllers.actions.UserRequest
import controllers.actions.UserResolveAction
import controllers.unlessNoCache
import controllers.ResourceCache
import database.repo.schedule.SemesterPlanRepository
import database.repo.PermissionRepository
import models.schedule.SemesterPhases
import models.schedule.SemesterPlanType
import models.Semester
import permission.SchedulePlanningCheck
import play.api.cache.Cached
import play.api.libs.json.Json
import play.api.libs.json.Reads
import play.api.mvc.*
import security.ClientErrorResponse
import service.schedule.HolidayService

@Singleton
final class SemesterPlanController @Inject() (
    cc: ControllerComponents,
    repo: SemesterPlanRepository,
    holidayService: HolidayService,
    cached: Cached,
    cache: ResourceCache,
    auth: AuthorizationAction,
    val permissionRepository: PermissionRepository,
    val clientErrors: ClientErrorResponse,
    implicit val ctx: ExecutionContext
) extends AbstractController(cc)
    with UserResolveAction
    with SchedulePlanningCheck {

  import SemesterPlanController.*

  /** Entries of the `semester` query parameter, or of the current and next semester. */
  def allByNow() =
    cache("semesterplan", 1.hour) {
      Action.async { request =>
        val range = Try {
          request.getQueryString("semester") match {
            case Some(id) =>
              val (from, to) = Semester.dateRange(id)
              (from.toLocalDate, to.toLocalDate)
            case None =>
              val today = LocalDate.now(ZoneId.of("Europe/Berlin"))
              (Semester.of(today).start, Semester.next(today).end)
          }
        }
        range.toEither match {
          case Right((from, to)) => repo.all(from, to).map(es => Ok(Json.toJson(es)))
          case Left(_)           => Future.successful(BadRequest("Invalid semester"))
        }
      }
    }

  def create() =
    auth(parse.json[SemesterPlanInput]).andThen(resolveUser).andThen(canUpdatePlanDraft).async {
      (r: UserRequest[SemesterPlanInput]) =>
        validated(r.body)(label =>
          repo
            .create(r.body.start, r.body.end, r.body.kind, label)
            .andThen(invalidate("semesterplan"))
            .map(e => Created(Json.toJson(e)))
        )
    }

  def update(id: UUID) =
    auth(parse.json[SemesterPlanInput]).andThen(resolveUser).andThen(canUpdatePlanDraft).async {
      (r: UserRequest[SemesterPlanInput]) =>
        validated(r.body)(label =>
          repo
            .update(id, r.body.start, r.body.end, r.body.kind, label)
            .andThen(invalidate("semesterplan"))
            .map(_.fold(notFound(s"semester plan entry $id"))(e => Ok(Json.toJson(e))))
        )
    }

  def delete(id: UUID) =
    auth.andThen(resolveUser).andThen(canUpdatePlanDraft).async { (_: UserRequest[AnyContent]) =>
      repo
        .delete(id)
        .andThen(invalidate("semesterplan"))
        .map(if _ then NoContent else notFound(s"semester plan entry $id"))
    }

  def phases() =
    cache("semesterphases", 1.hour)(Action.async(_ => repo.allPhases().map(ps => Ok(Json.toJson(ps)))))

  def upsertPhases() =
    auth(parse.json[SemesterPhases]).andThen(resolveUser).andThen(canUpdatePlanDraft).async {
      (r: UserRequest[SemesterPhases]) =>
        repo.upsertPhases(r.body).andThen(invalidate("semesterphases")).map(_ => Ok(Json.toJson(r.body)))
    }

  def deletePhases(semester: String) =
    auth.andThen(resolveUser).andThen(canUpdatePlanDraft).async { (_: UserRequest[AnyContent]) =>
      repo
        .deletePhases(semester)
        .andThen(invalidate("semesterphases"))
        .map(if _ then NoContent else notFound(s"semester phases of $semester"))
    }

  def holidays() =
    cached.unlessNoCache(r => r.method + r.uri, 200, 1.hour) {
      Action.async(_ => holidayService.holidaysByNow().map(js => Ok(Json.toJson(js))))
    }

  private def invalidate[A](resource: String): PartialFunction[Try[A], Unit] = {
    case Success(_) => cache.invalidate(resource)
  }

  /**
   * Calls `f` with the trimmed label, `None` if blank, of an input whose start is not after its end, and maps a
   * violation of `semester_plan_no_overlap`.
   */
  private def validated(in: SemesterPlanInput)(f: Option[String] => Future[Result]): Future[Result] =
    if in.start.isAfter(in.end) then Future.successful(BadRequest(Json.obj("message" -> "start must not be after end")))
    else
      f(in.label.map(_.trim).filter(_.nonEmpty)).recover {
        case e: SQLException if e.getSQLState == "23P01" =>
          Conflict(Json.obj("message" -> "entry overlaps another entry of the same kind"))
      }

  private def notFound(what: String) = NotFound(Json.obj("message" -> s"$what not found"))
}

object SemesterPlanController {
  final case class SemesterPlanInput(start: LocalDate, end: LocalDate, kind: SemesterPlanType, label: Option[String])

  given Reads[SemesterPlanInput] = Json.reads
}
