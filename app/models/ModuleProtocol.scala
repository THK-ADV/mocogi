package models

import java.util.UUID

import scala.math.Ordering.Implicits.seqOrdering

import parsing.types.ModuleContent
import play.api.libs.json.Format
import play.api.libs.json.Json

case class ModuleProtocol(
    id: Option[UUID],
    metadata: MetadataProtocol,
    deContent: ModuleContent,
    enContent: ModuleContent
) {

  /**
   * Returns the canonical form of this protocol: strings trimmed and lists sorted, as printing and parsing the module
   * would yield. Equal modules are therefore equal after normalization, regardless of input order and whitespace.
   */
  def normalize(): ModuleProtocol = {
    def prerequisite(entry: Option[ModulePrerequisiteEntryProtocol]) =
      entry
        .map(e => ModulePrerequisiteEntryProtocol(e.text.trim, e.modules.sorted))
        .filter(e => e.text.nonEmpty || e.modules.nonEmpty)

    val m = metadata
    copy(
      metadata = m.copy(
        title = m.title.trim,
        abbrev = m.abbrev.trim,
        moduleRelation = m.moduleRelation.map(r => ModuleRelationProtocol(r.children.sorted)),
        moduleManagement = m.moduleManagement.sorted,
        lecturers = m.lecturers.sorted,
        assessmentMethods = ModuleAssessmentMethodsProtocol(
          m.assessmentMethods.mandatory
            .map(e => e.copy(precondition = e.precondition.sorted))
            .sortBy(e => (e.method, e.percentage, e.precondition))
        ),
        examPhases = m.examPhases.sorted,
        prerequisites = ModulePrerequisitesProtocol(
          prerequisite(m.prerequisites.recommended),
          prerequisite(m.prerequisites.required)
        ),
        po = ModulePOProtocol(
          m.po.mandatory
            .map(e => e.copy(recommendedSemester = e.recommendedSemester.sorted))
            .sortBy(e => (e.po, e.specialization)),
          m.po.optional
            .map(e => e.copy(recommendedSemester = e.recommendedSemester.sorted))
            .sortBy(e => (e.po, e.specialization, e.instanceOf))
        ),
        taughtWith = m.taughtWith.sorted,
        attendanceRequirement =
          m.attendanceRequirement.map(a => AttendanceRequirement(a.min.trim, a.reason.trim, a.absence.trim)),
        assessmentPrerequisite =
          m.assessmentPrerequisite.map(a => AssessmentPrerequisite(a.modules.trim, a.reason.trim))
      ),
      deContent = deContent.normalized(),
      enContent = enContent.normalized()
    )
  }
}

object ModuleProtocol {
  given Format[ModuleProtocol] = Json.format
}
