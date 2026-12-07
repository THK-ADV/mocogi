package database.table

import java.time.Instant
import java.util.UUID

import database.Schema
import slick.jdbc.PostgresProfile.api.*

/** Exam appointment of an exam plan in the plan's phase. Reads use `functions.sql`. */
private[database] final class ExamEntryDraftTable(tag: Tag)
    extends Table[(UUID, UUID, UUID, Instant, Instant, Option[Int], Option[String])](
      tag,
      Some(Schema.Exams.name),
      "exam_entry_draft"
    ) {

  def id = column[UUID]("id", O.PrimaryKey)

  def plan = column[UUID]("plan")

  def exam = column[UUID]("exam")

  def start = column[Instant]("start")

  def end = column[Instant]("end")

  def expectedParticipants = column[Option[Int]]("expected_participants")

  def assessmentMethod = column[Option[String]]("assessment_method")

  override def * = (id, plan, exam, start, end, expectedParticipants, assessmentMethod)
}
