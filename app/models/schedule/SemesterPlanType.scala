package models.schedule

import play.api.libs.json.Format
import play.api.libs.json.JsonValidationError
import play.api.libs.json.Reads
import play.api.libs.json.Writes

/**
 * Kind of a semester plan entry. The lecture period is modelled by [[SemesterPhases]], events are bookings and public
 * holidays come from [[service.schedule.HolidayService]].
 */
enum SemesterPlanType(val id: String) {
  case Exam           extends SemesterPlanType("exam")
  case Block          extends SemesterPlanType("block")
  case ClosedBuilding extends SemesterPlanType("closed_building")
}

object SemesterPlanType {

  /** Partial, so that unknown ids become a JSON validation error instead of a `MatchError`. */
  def apply: PartialFunction[String, SemesterPlanType] = {
    case "exam"            => Exam
    case "block"           => Block
    case "closed_building" => ClosedBuilding
  }

  given Format[SemesterPlanType] =
    Format(
      Reads.of[String].collect(JsonValidationError("unknown semester plan type"))(apply),
      Writes.of[String].contramap(_.id)
    )
}
