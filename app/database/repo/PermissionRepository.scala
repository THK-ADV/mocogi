package database.repo

import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import auth.CampusId
import database.table.core.IdentityTable
import database.table.core.POTable
import database.table.core.StudyProgramPersonTable
import database.table.PermissionTable
import models.core.Identity
import models.UniversityRole
import models.UserInfo
import permission.PermissionType.Admin
import permission.PermissionType.ApprovalFastForward
import permission.PermissionType.ArtifactsCreate
import permission.PermissionType.ArtifactsPreview
import permission.PermissionType.ExamPlanning
import permission.PermissionType.Module
import permission.PermissionType.SchedulePlanning
import permission.Permissions
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import play.api.libs.json.JsNull
import play.api.libs.json.JsValue
import play.api.libs.json.Json
import slick.jdbc.JdbcProfile

@Singleton
final class PermissionRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider,
    implicit val ctx: ExecutionContext
) extends HasDatabaseConfigProvider[JdbcProfile] {
  import database.table.universityRoleColumnType
  import database.MyPostgresProfile.MyAPI.simpleStrListTypeMapper
  import profile.api.*

  private def tableQuery              = TableQuery[PermissionTable]
  private def identityQuery           = TableQuery[IdentityTable]
  private def studyProgramPersonQuery = TableQuery[StudyProgramPersonTable]

  private def poTableQuery = TableQuery[POTable].filter(p => !p.isExpired())

  private val teachingUnits = Set("inf", "ing")

  /**
   * Roles and teaching units cover non-expired POs. Explicit PO grants are kept as given.
   * An admin only gets the admin entry, even when they also have other grants or roles.
   */
  def all(campusId: CampusId): Future[Option[(Identity.Person, Permissions)]] = {
    val person = identityQuery.filter(a => a.isActive && a.campusId === campusId.value && a.isPerson)
    db.run(person.take(2).result.flatMap {
      case Seq(p) => permissions(p.id).map(perms => Some((Identity.toPersonUnsafe(p), perms)))
      case _      => DBIO.successful(None)
    })
  }

  private def permissions(person: String): DBIO[Permissions] =
    for {
      granted <- tableQuery.filter(_.person === person).result
      isAdmin = granted.exists(_.permType.isAdmin)
      roles <-
        if isAdmin then DBIO.successful(Nil)
        else
          studyProgramPersonQuery
            .filter(_.person === person)
            .join(poTableQuery)
            .on(_.studyProgram === _.studyProgram)
            .map((a, b) => (a.role, a.isPAV, b.id))
            .result
      pos <-
        if isAdmin || granted.exists(_.context.exists(_.exists(teachingUnits))) then poTableQuery.map(_.id).result
        else DBIO.successful(Nil)
    } yield
      if isAdmin then Permissions(Map(Admin -> pos.toSet))
      else {
        val byUnit     = teachingUnits.map(unit => unit -> pos.filter(_.startsWith(unit))).toMap
        val fromGrants = granted.map { p =>
          val resolved = p.context.getOrElse(Nil).flatMap { id =>
            byUnit.getOrElse(id, List(id))
          }
          p.permType -> resolved.toSet
        }

        /** Module editing requires the exact database role "pav". Artifact roles decode case-insensitively. */
        val fromRoles = roles.flatMap {
          case (UniversityRole.PAV, true, po)  => Seq(Module -> Set(po), ArtifactsCreate -> Set(po))
          case (UniversityRole.PAV, false, po) => Seq(ArtifactsCreate -> Set(po))
          case (UniversityRole.SGL, _, po)     => Seq(ArtifactsPreview -> Set(po))
        }
        Permissions((fromGrants ++ fromRoles).groupMapReduce(_._1)(_._2)(_ ++ _))
      }

  def getUserInfo(userId: String, campusId: CampusId, permissions: Permissions): Future[UserInfo] = {
    val query = sql"select * from modules.get_user_info($userId::text, ${campusId.value}::text)"
      .as[(Boolean, Boolean, Boolean, Int, Int)]
      .head
    db.run(query).map { (isDirector, isPAV, hasModules, rejectedReviews, reviewsToApprove) =>
      val hasModulesToEdit              = hasModules || permissions.hasAnyPermission(Module)
      val hasSchedulePlanningPrivileges = permissions.hasAnyPermission(SchedulePlanning)
      val hasExamPlanningPrivileges     = permissions.hasAnyPermission(ExamPlanning)
      UserInfo(
        hasDirectorPrivileges = isDirector || permissions.hasAnyPermission(ArtifactsPreview, ArtifactsCreate),
        hasModuleReviewPrivileges = isPAV || permissions.isAdmin,
        hasModulesToEdit = hasModulesToEdit,
        rejectedReviews = rejectedReviews,
        reviewsToApprove = reviewsToApprove,
        fastForwardApprovalPOs = permissions.request(ApprovalFastForward),
        hasExtendedModuleEditPermissions = permissions.isAdmin,
        hasSchedulePlanningPrivileges = hasSchedulePlanningPrivileges,
        hasScheduleBookingPrivileges = permissions.hasScheduleBooking,
        hasExamPlanningPrivileges = hasExamPlanningPrivileges,
        hasSchedulePlanningViewPrivileges = hasModulesToEdit || hasSchedulePlanningPrivileges,
        hasExamPlanningViewPrivileges = hasModulesToEdit || hasExamPlanningPrivileges,
        hasCoreDataEditPrivileges = permissions.isAdmin
      )
    }
  }

  def all(): Future[Seq[JsValue]] = {
    val action = tableQuery
      .join(identityQuery.filter(_.isPerson))
      .on(_.person === _.id)
      .result
      .map(_.map {
        case (perm, id) =>
          val person = Json.obj(
            "id"        -> id.id,
            "firstname" -> id.firstname.getOrElse("???"),
            "lastname"  -> id.lastname.getOrElse("???")
          )
          Json.obj(
            "id"       -> perm.id,
            "person"   -> person,
            "permType" -> perm.permType,
            "context"  -> perm.context.fold(JsNull)(Json.toJson(_))
          )
      })
    db.run(action)
  }

  // A second permission of the same type for the person is rejected by the unique index on (person, type).
  def create(perm: permission.Permission): Future[Unit] =
    db.run(tableQuery += database.table.Permission(0, perm.permType, perm.person, perm.context)).map(_ => ())

  def updateContext(id: Long, context: Option[List[String]]): Future[Int] =
    db.run(tableQuery.filter(_.id === id).map(_.context).update(context))

  def delete(id: Long): Future[Int] = db.run(tableQuery.filter(_.id === id).delete)
}
