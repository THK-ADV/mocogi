package models

import java.time.LocalDateTime
import java.util.UUID

import controllers.json.JsonNullWritable
import models.core.ExamPhases.ExamPhase
import play.api.libs.json.Json
import play.api.libs.json.Reads
import play.api.libs.json.Writes

/**
 * Exam plan of a semester and exam phase. It can be published any number of times until it is closed, which is final.
 */
case class ExamPlan(
    id: UUID,
    semester: String,
    phase: String,
    createdAt: LocalDateTime,
    updatedAt: LocalDateTime,
    publishedAt: Option[LocalDateTime],
    closedAt: Option[LocalDateTime]
)

case class ExamPlanProtocol(semester: String, phase: String)

object ExamPlan extends JsonNullWritable {
  given Writes[ExamPlan] = Json.writes

  /** Ids of the exam phases offers may have, all except `none`. */
  def offerPhases: Set[String] = ExamPhase.all.toList.map(_.id).toSet - ExamPhase.none.id

  /** Ids of the exam phases of new exam plans, all except `none` and the deprecated ones. */
  def phases: Set[String] = offerPhases -- ExamPhase.deprecated.map(_.id)
}

object ExamPlanProtocol {
  given Reads[ExamPlanProtocol] = Json.reads

  /** Throws an `IllegalArgumentException` for an invalid semester or phase. */
  def validate(p: ExamPlanProtocol): Unit = {
    require(p.semester.matches("(sose|wise)_\\d{4}"), s"invalid semester ${p.semester}")
    require(ExamPlan.phases(p.phase), s"unknown exam phase ${p.phase}")
  }
}
