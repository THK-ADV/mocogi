package models.schedule

import java.time.LocalDate
import java.util.UUID

import controllers.json.JsonNullWritable
import play.api.libs.json.Json
import play.api.libs.json.Writes

case class SemesterPlan(id: UUID, start: LocalDate, end: LocalDate, kind: SemesterPlanType, label: Option[String])

object SemesterPlan extends JsonNullWritable {
  given Writes[SemesterPlan] = Json.writes
}
