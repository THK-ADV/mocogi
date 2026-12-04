package database.table

import java.util.UUID

import database.Schema
import slick.jdbc.PostgresProfile.api.*

private[database] final class CourseTable(tag: Tag)
    extends Table[(UUID, String, String, String)](tag, Some(Schema.Courses.name), "course") {

  def id = column[UUID]("id", O.PrimaryKey)

  def name = column[String]("name")

  def abbrev = column[String]("abbrev")

  /** `first_half`, `second_half` or `full` of the semester. */
  def phase = column[String]("phase")

  override def * = (id, name, abbrev, phase)
}

/** Assignment of a course to a module with own courses. */
private[database] final class CourseModuleTable(tag: Tag)
    extends Table[(UUID, UUID)](tag, Some(Schema.Courses.name), "course_module") {

  def course = column[UUID]("course")

  def module = column[UUID]("module")

  override def * = (course, module)
}
