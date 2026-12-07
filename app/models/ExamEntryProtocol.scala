package models

import java.time.Instant
import java.time.ZoneId
import java.util.UUID

import play.api.libs.functional.syntax.*
import play.api.libs.json.*

/** Creates an exam appointment of any exam in its plan's phase. Module and examiner data are resolved from the exam. */
case class ExamEntryCreate(
    exam: UUID,
    assessmentMethod: String,
    start: Instant,
    end: Instant,
    expectedParticipants: Option[Int]
)

/** Replaces the planning fields. All keys are required; legacy appointments may have no selected assessment method. */
case class ExamEntryUpdate(
    start: Instant,
    end: Instant,
    expectedParticipants: Option[Int],
    assessmentMethod: Option[String]
)

/**
 * Room of an exam appointment with its seats and invigilators. Unknown counts are `None`. The invigilators must not
 * exceed a known `requiredInvigilators`. `partitionBy` and `partitionValue` are free labels of the participants in this
 * room, e.g. `Nachname` and `A-Me`, both `None` if unspecified.
 */
case class ExamRoomAllocation(
    room: UUID,
    allocatedSeats: Option[Int],
    requiredInvigilators: Option[Int],
    invigilators: List[String],
    partitionBy: Option[String],
    partitionValue: Option[String]
)

object ExamEntryCreate {
  given Reads[ExamEntryCreate] = Json.reads
}

object ExamEntryUpdate {
  given Reads[ExamEntryUpdate] =
    (__ \ "start")
      .read[Instant]
      .and((__ \ "end").read[Instant])
      .and((__ \ "expectedParticipants").read(using Reads.optionWithNull[Int]))
      .and((__ \ "assessmentMethod").read(using Reads.optionWithNull[String]))(ExamEntryUpdate.apply)

  private val zone = ZoneId.of("Europe/Berlin")

  /**
   * Throws an `IllegalArgumentException` unless the appointment ends after it starts on the same day in Berlin and the
   * expected participants are not negative.
   */
  def validate(start: Instant, end: Instant, expectedParticipants: Option[Int]): Unit = {
    require(end.isAfter(start), "end must be after start")
    require(start.atZone(zone).toLocalDate == end.atZone(zone).toLocalDate, "start and end must be on the same day")
    require(expectedParticipants.forall(_ >= 0), "expectedParticipants must not be negative")
  }
}

object ExamRoomAllocation {
  given Format[ExamRoomAllocation] = Json.format
}

/**
 * Selection of the planning pool of an exam plan: offers in one of `phases` with one of `assessmentMethods`, where an
 * empty list matches any. `availableInvigilators` are the person ids automatic invigilator assignment chooses from and
 * do not affect the pool. Lists are read as sorted sets and default to empty.
 */
case class ExamPoolConfig(
    phases: List[String] = Nil,
    assessmentMethods: List[String] = Nil,
    availableInvigilators: List[String] = Nil
)

object ExamPoolConfig {
  given Reads[ExamPoolConfig] =
    Json
      .using[Json.WithDefaultValues]
      .reads[ExamPoolConfig]
      .map(c =>
        c.copy(
          phases = c.phases.distinct.sorted,
          assessmentMethods = c.assessmentMethods.distinct.sorted,
          availableInvigilators = c.availableInvigilators.distinct.sorted
        )
      )

  given OWrites[ExamPoolConfig] = Json.writes

  /** Configuration of a plan without a stored one: written exams of the plan's phase. */
  def default(phase: String) =
    ExamPoolConfig(List(phase), List("e-exam", "written-exam", "written-exam-answer-choice-method"))

  private val numbered = "(wise|sose)_\\d".r

  /** Whether `a` is a numbered phase like `wise_1`, which excludes the other numbered ones and the other semester's. */
  private def excludes(a: String, b: String) =
    numbered.matches(a) && (numbered.matches(b) || b.contains(if a.startsWith("wise") then "sose" else "wise"))

  /** Throws an `IllegalArgumentException` for unknown phases or phases excluding each other. */
  def validate(c: ExamPoolConfig): Unit = {
    val unknown = c.phases.filterNot(ExamPlan.offerPhases)
    require(unknown.isEmpty, s"unknown exam phases: ${unknown.mkString(", ")}")
    for a <- c.phases; b <- c.phases if a != b do require(!excludes(a, b), s"exam phases $a and $b exclude each other")
  }
}
