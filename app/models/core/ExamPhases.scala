package models.core

import cats.data.NonEmptyList
import controllers.json.NelWrites
import play.api.libs.json.JsString
import play.api.libs.json.Writes

object ExamPhases {
  opaque type ExamPhase = String

  object ExamPhase extends NelWrites {
    def none: ExamPhase = "none"

    @deprecated("Phases that modules and exam lists may still carry, but that are no longer offered for new selections")
    val deprecated: Set[ExamPhase] = Set("off_wise", "off_sose", "off_schedule")

    def all: NonEmptyList[ExamPhase] =
      NonEmptyList.of(
        "wise_1",
        "wise_2",
        "sose_1",
        "sose_2",
        "sose_3",
        "lecture_free",
        "in_course",
        "off_wise",
        "off_sose",
        "off_schedule",
        none
      )

    given Writes[ExamPhase] = Writes(JsString.apply)

    extension (self: ExamPhase) def id: String = self
  }
}
