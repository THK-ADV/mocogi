package models.schedule

import java.time.LocalDate

import scala.util.Try

import models.Semester
import play.api.libs.json.Format
import play.api.libs.json.Json
import play.api.libs.json.JsonValidationError

/** First and second half of a semester's lecture period, each inclusive. Courses of phase `full` span both. */
case class SemesterPhases(
    semester: String,
    firstHalfStart: LocalDate,
    firstHalfEnd: LocalDate,
    secondHalfStart: LocalDate,
    secondHalfEnd: LocalDate,
)

object SemesterPhases {

  /** Reads phases of a known semester whose halves are ordered, disjoint and within the semester. */
  given Format[SemesterPhases] =
    Format(
      Json
        .reads[SemesterPhases]
        .filter(JsonValidationError("halves must be ordered, disjoint and within the semester")) { p =>
          Try(Semester.dateRange(p.semester))
            .map { (from, to) =>
              !p.firstHalfStart.isBefore(from.toLocalDate) &&
              !p.firstHalfStart.isAfter(p.firstHalfEnd) &&
              p.firstHalfEnd.isBefore(p.secondHalfStart) &&
              !p.secondHalfStart.isAfter(p.secondHalfEnd) &&
              p.secondHalfEnd.isBefore(to.toLocalDate)
            }
            .getOrElse(false)
        },
      Json.writes
    )
}
