package database.table.schedule

import java.time.LocalDate
import java.util.UUID

import database.Schema
import models.schedule.SemesterPhases
import models.schedule.SemesterPlan
import models.schedule.SemesterPlanType
import slick.jdbc.PostgresProfile.api.*

private[database] final class SemesterPlanTable(tag: Tag)
    extends Table[SemesterPlan](tag, Some(Schema.Schedule.name), "semester_plan") {

  given BaseColumnType[SemesterPlanType] = MappedColumnType.base[SemesterPlanType, String](_.id, SemesterPlanType.apply)

  def id = column[UUID]("id", O.PrimaryKey)

  def start = column[LocalDate]("start")

  def end = column[LocalDate]("end")

  def kind = column[SemesterPlanType]("kind")

  def label = column[Option[String]]("label")

  override def * = (id, start, end, kind, label) <> (SemesterPlan.apply.tupled, SemesterPlan.unapply)
}

private[database] final class SemesterPhasesTable(tag: Tag)
    extends Table[SemesterPhases](tag, Some(Schema.Schedule.name), "semester_phases") {

  def semester = column[String]("semester", O.PrimaryKey)

  def firstHalfStart = column[LocalDate]("first_half_start")

  def firstHalfEnd = column[LocalDate]("first_half_end")

  def secondHalfStart = column[LocalDate]("second_half_start")

  def secondHalfEnd = column[LocalDate]("second_half_end")

  override def * =
    (semester, firstHalfStart, firstHalfEnd, secondHalfStart, secondHalfEnd) <> (
      SemesterPhases.apply.tupled,
      SemesterPhases.unapply
    )
}
