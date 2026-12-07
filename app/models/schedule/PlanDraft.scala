package models.schedule

import java.time.LocalDateTime
import java.util.UUID

import controllers.json.JsonNullWritable
import play.api.libs.json.Json
import play.api.libs.json.Reads
import play.api.libs.json.Writes

case class PlanDraft(
    id: UUID,
    semester: String,
    createdAt: LocalDateTime,
    updatedAt: LocalDateTime,
    publishedAt: Option[LocalDateTime]
)

case class PlanDraftProtocol(semester: String)

object PlanDraft extends JsonNullWritable {
  given Writes[PlanDraft] = Json.writes
}

object PlanDraftProtocol {
  given Reads[PlanDraftProtocol] = Json.reads
}
