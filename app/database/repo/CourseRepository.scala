package database.repo

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import database.table.CourseModuleTable
import database.table.CourseTable
import database.table.ModuleTable
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import play.api.libs.json.JsValue
import slick.jdbc.JdbcProfile

@Singleton
final class CourseRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider,
    implicit val ctx: ExecutionContext
) extends HasDatabaseConfigProvider[JdbcProfile] {
  import database.MyPostgresProfile.MyAPI.getJson
  import database.MyPostgresProfile.MyAPI.getJsonOption
  import database.MyPostgresProfile.MyAPI.setUUIDArray
  import profile.api.*

  private val courses     = TableQuery[CourseTable]
  private val assignments = TableQuery[CourseModuleTable]

  /**
   * All courses and the active modules with own courses but none, see `courses.get_courses` and
   * `courses.modules_without_course`.
   */
  def all(): Future[JsValue] =
    db.run(
      sql"""SELECT jsonb_build_object(
              'courses', courses.get_courses(NULL),
              'modulesWithoutCourse', courses.modules_without_course())"""
        .as[JsValue]
        .head
    )

  /** Creates the course and returns it. */
  def create(name: String, abbrev: String, phase: String, modules: Set[UUID]): Future[JsValue] = {
    val id     = UUID.randomUUID()
    val action = assignable(modules) >>
      (courses += (id, name, abbrev, phase)) >>
      (assignments ++= modules.map(id -> _)) >>
      get(id)
    db.run(action.transactionally)
  }

  /**
   * Replaces name, abbreviation, phase and modules of the course, writing only what changes, or returns `None` if it
   * does not exist.
   */
  def update(id: UUID, name: String, abbrev: String, phase: String, modules: Set[UUID]): Future[Option[JsValue]] =
    db.run(
      lock(Set(id)).flatMap { found =>
        if !found then DBIO.successful(None)
        else
          for {
            _ <- assignable(modules)
            _ <- courses
              .filter(c => c.id === id && (c.name =!= name || c.abbrev =!= abbrev || c.phase =!= phase))
              .map(c => (c.name, c.abbrev, c.phase))
              .update((name, abbrev, phase))
            _       <- assignments.filter(a => a.course === id && !a.module.inSet(modules)).delete
            current <- assignments.filter(_.course === id).map(_.module).result
            _       <- assignments ++= (modules -- current).map(id -> _)
            json    <- get(id)
          } yield Some(json)
      }.transactionally
    )

  /** Adds the module to the course, returning false if the course does not exist. */
  def addModule(id: UUID, module: UUID): Future[Boolean] =
    db.run(
      lock(Set(id)).flatMap { found =>
        if !found then DBIO.successful(false)
        else
          assignable(Set(module)) >>
            sqlu"""INSERT INTO courses.course_module(course, module)
                   VALUES (${id.toString}::uuid, ${module.toString}::uuid)
                   ON CONFLICT DO NOTHING""".map(_ => true)
      }.transactionally
    )

  /** All courses with the ids of their modules, see `courses.course_options`. */
  def options(): Future[String] =
    db.run(sql"SELECT courses.course_options()".as[String].head)

  /** Lecturers and POs of the course's modules, see `courses.course_defaults`, or `None` if it does not exist. */
  def defaults(id: UUID): Future[Option[JsValue]] =
    db.run(sql"SELECT courses.course_defaults(${id.toString}::uuid)".as[Option[JsValue]].head)

  /**
   * Deletes the course unless a schedule entry, draft or booking references it.
   *
   * @return `None` if the course does not exist, `Some(false)` if it is referenced
   */
  def delete(id: UUID): Future[Option[Boolean]] =
    db.run(
      lock(Set(id)).flatMap { found =>
        if !found then DBIO.successful(None)
        else
          sql"""SELECT EXISTS (SELECT FROM schedule.schedule_entry WHERE course = ${id.toString}::uuid)
                    OR EXISTS (SELECT FROM schedule.schedule_entry_draft WHERE course = ${id.toString}::uuid)
                    OR EXISTS (SELECT FROM schedule.booking WHERE course = ${id.toString}::uuid)"""
            .as[Boolean]
            .head
            .flatMap(referenced =>
              if referenced then DBIO.successful(Some(false))
              else courses.filter(_.id === id).delete.map(_ => Some(true))
            )
      }.transactionally
    )

  /**
   * Merges the sources into the target with their schedule entries, drafts and bookings, see `courses.merge_courses`,
   * and returns whether all courses exist. The
   * modules of the sources are locked after the courses, so that a module sync cannot take their own courses while
   * their assignments are copied to the target.
   */
  def merge(target: UUID, sources: Set[UUID], name: String, abbrev: String, phase: String): Future[Boolean] =
    db.run(
      lock(sources + target).flatMap { found =>
        if !found then DBIO.successful(false)
        else
          lockModules(_.id.in(assignments.filter(_.course.inSet(sources)).map(_.module))) >>
            sql"""SELECT courses.merge_courses(
                    ${target.toString}::uuid, ${sources.toList}::uuid[], $name, $abbrev, $phase)"""
              .as[Option[String]]
              .map(_ => true)
      }.transactionally
    )

  /**
   * Fails unless all modules exist and have own courses. The rows are locked before the check, so that module syncs,
   * which lock them first as well, cannot change the eligibility until the transaction ends.
   */
  private def assignable(modules: Set[UUID]): DBIO[Unit] =
    for {
      _     <- lockModules(_.id.inSet(modules))
      valid <- TableQuery[ModuleTable].filter(m => m.id.inSet(modules) && m.hasOwnExamsAndCourses).map(_.id).result
      invalid = modules -- valid
      _ <-
        if invalid.isEmpty then DBIO.unit
        else
          DBIO.failed(
            IllegalArgumentException(s"unknown modules or modules without own courses: ${invalid.mkString(", ")}")
          )
    } yield ()

  /** Locks the courses in a fixed order and returns whether all exist. */
  private def lock(ids: Set[UUID]): DBIO[Boolean] =
    courses.filter(_.id.inSet(ids)).sortBy(_.id).map(_.id).forUpdate.result.map(_.size == ids.size)

  /** Locks the selected module rows in a fixed order. */
  private def lockModules(selected: ModuleTable => Rep[Boolean]): DBIO[Seq[UUID]] =
    TableQuery[ModuleTable].filter(selected).sortBy(_.id).map(_.id).forUpdate.result

  private def get(id: UUID): DBIO[JsValue] =
    sql"SELECT courses.get_courses(${List(id)}::uuid[]) -> 0".as[JsValue].head
}
