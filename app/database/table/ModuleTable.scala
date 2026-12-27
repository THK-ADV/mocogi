package database.table

import java.time.LocalDateTime
import java.util.UUID

import scala.reflect.ClassTag

import cats.data.NonEmptyList
import database.Schema
import models.*
import models.core.ModuleStatus
import models.core.ModuleType
import parsing.types.ModuleContent
import parsing.types.ModuleParticipants
import play.api.libs.json.Format
import play.api.libs.json.JsValue
import play.api.libs.json.Json
import slick.jdbc.PostgresProfile.api.*

private[database] case class ModuleDbEntry(
    id: UUID,
    lastModified: LocalDateTime,
    title: String,
    abbrev: String,
    moduleType: String,
    ects: Double,
    language: String,
    duration: Int,
    season: String,
    workload: ModuleWorkload,
    status: String,
    location: String,
    examiner: Examiner.ID,
    examPhases: NonEmptyList[String],
    participants: Option[ModuleParticipants],
    recommendedPrerequisites: Option[ModulePrerequisiteEntryProtocol],
    requiredPrerequisites: Option[ModulePrerequisiteEntryProtocol],
    attendanceRequirement: Option[AttendanceRequirement],
    assessmentPrerequisite: Option[AssessmentPrerequisite],
    deContent: ModuleContent,
    enContent: ModuleContent
)

private object ModuleTable {
  import database.MyPostgresProfile.MyAPI.playJsonTypeMapper
  import database.MyPostgresProfile.MyAPI.simpleStrListTypeMapper

  private def jsonColumnType[A: Format: ClassTag]: BaseColumnType[A] =
    MappedColumnType.base[A, JsValue](Json.toJson(_), _.validate[A].get)

  given BaseColumnType[ModuleWorkload]                  = jsonColumnType
  given BaseColumnType[ModuleParticipants]              = jsonColumnType
  given BaseColumnType[ModulePrerequisiteEntryProtocol] = jsonColumnType
  given BaseColumnType[AttendanceRequirement]           = jsonColumnType
  given BaseColumnType[AssessmentPrerequisite]          = jsonColumnType

  given BaseColumnType[NonEmptyList[String]] =
    MappedColumnType.base[NonEmptyList[String], List[String]](_.toList, NonEmptyList.fromListUnsafe)
}

private[database] final class ModuleTable(tag: Tag)
    extends Table[ModuleDbEntry](tag, Some(Schema.Modules.name), "module") {

  import ModuleTable.given

  def id = column[UUID]("id", O.PrimaryKey)

  def lastModified = column[LocalDateTime]("last_modified")

  def title = column[String]("title")

  def abbrev = column[String]("abbrev")

  def moduleType = column[String]("module_type")

  def ects = column[Double]("ects")

  def language = column[String]("language")

  def duration = column[Int]("duration")

  def season = column[String]("season")

  def workload = column[ModuleWorkload]("workload")

  def status = column[String]("status")

  def location = column[String]("location")

  def firstExaminer = column[String]("first_examiner")

  def secondExaminer = column[String]("second_examiner")

  def examPhases = column[NonEmptyList[String]]("exam_phases")

  def participants = column[Option[ModuleParticipants]]("participants")

  def recommendedPrerequisites = column[Option[ModulePrerequisiteEntryProtocol]]("recommended_prerequisites")

  def requiredPrerequisites = column[Option[ModulePrerequisiteEntryProtocol]]("required_prerequisites")

  def attendanceRequirement = column[Option[AttendanceRequirement]]("attendance_requirement")

  def assessmentPrerequisite = column[Option[AssessmentPrerequisite]]("assessment_prerequisite")

  def learningOutcomeDe = column[String]("learning_outcome_de")

  def learningOutcomeEn = column[String]("learning_outcome_en")

  def moduleContentDe = column[String]("module_content_de")

  def moduleContentEn = column[String]("module_content_en")

  def learningMethodsDe = column[String]("learning_methods_de")

  def learningMethodsEn = column[String]("learning_methods_en")

  def literatureDe = column[String]("literature_de")

  def literatureEn = column[String]("literature_en")

  def particularitiesDe = column[String]("particularities_de")

  def particularitiesEn = column[String]("particularities_en")

  def isActive(): Rep[Boolean] = this.status === ModuleStatus.activeId

  def isGeneric: Rep[Boolean] = this.moduleType === ModuleType.genericId

  /** Whether the module defines its own exams, i.e. it is neither generic nor a child module. */
  def hasOwnExams: Rep[Boolean] = !isGeneric && !TableQuery[ModuleRelationTable].filter(_.child === id).exists

  /** Whether the module holds its own courses, i.e. it is neither generic nor a child module. */
  def hasOwnCourses: Rep[Boolean] = !isGeneric && !TableQuery[ModuleRelationTable].filter(_.child === id).exists

  override def * =
    (
      id,
      lastModified,
      title,
      abbrev,
      moduleType,
      ects,
      language,
      duration,
      season,
      workload,
      status,
      location,
      (firstExaminer, secondExaminer) <> (Examiner.apply[String], Examiner.unapply[String]),
      examPhases,
      participants,
      recommendedPrerequisites,
      requiredPrerequisites,
      attendanceRequirement,
      assessmentPrerequisite,
      (learningOutcomeDe, moduleContentDe, learningMethodsDe, literatureDe, particularitiesDe) <>
        (ModuleContent.apply, ModuleContent.unapply),
      (learningOutcomeEn, moduleContentEn, learningMethodsEn, literatureEn, particularitiesEn) <>
        (ModuleContent.apply, ModuleContent.unapply)
    ) <> (ModuleDbEntry.apply, ModuleDbEntry.unapply)
}
