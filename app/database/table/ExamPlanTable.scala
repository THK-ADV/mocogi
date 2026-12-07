package database.table

import java.time.LocalDateTime
import java.util.UUID

import database.Schema
import models.ExamPlan
import slick.jdbc.PostgresProfile.api.*

private[database] final class ExamPlanTable(tag: Tag)
    extends Table[ExamPlan](tag, Some(Schema.Exams.name), "exam_plan") {

  def id = column[UUID]("id", O.PrimaryKey)

  def semester = column[String]("semester")

  def phase = column[String]("phase")

  def createdAt = column[LocalDateTime]("created_at")

  def updatedAt = column[LocalDateTime]("updated_at")

  def publishedAt = column[Option[LocalDateTime]]("published_at")

  def closedAt = column[Option[LocalDateTime]]("closed_at")

  override def * =
    (id, semester, phase, createdAt, updatedAt, publishedAt, closedAt) <> (ExamPlan.apply.tupled, ExamPlan.unapply)
}
