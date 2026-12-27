package parsing.types

import models.*
import play.api.libs.json.Json
import play.api.libs.json.Writes

case class Module(
    metadata: Metadata,
    deContent: ModuleContent,
    enContent: ModuleContent
) {
  def normalized(): Module = {
    def prerequisite(entry: ModulePrerequisiteEntry) =
      entry.copy(text = entry.text.trim, modules = entry.modules.sortBy(_.id))

    val m = metadata
    copy(
      metadata = m.copy(
        title = m.title.trim,
        abbrev = m.abbrev.trim,
        prerequisites = ModulePrerequisites(
          m.prerequisites.recommended.map(prerequisite),
          m.prerequisites.required.map(prerequisite)
        ),
        assessmentMethods = ModuleAssessmentMethods(
          m.assessmentMethods.mandatory
            .map(e => e.copy(precondition = e.precondition.sortBy(_.id)))
            .sortBy(_.method.id)
        ),
        pos = ModulePOs(
          m.pos.mandatory.map(e => e.copy(recommendedSemester = e.recommendedSemester.sorted)).sortBy(_.po.id),
          m.pos.optional.map(e => e.copy(recommendedSemester = e.recommendedSemester.sorted)).sortBy(_.po.id)
        ),
        responsibilities = ModuleResponsibilities(
          m.responsibilities.moduleManagement.sortBy(_.id),
          m.responsibilities.lecturers.sortBy(_.id)
        )
      ),
      deContent = deContent.normalized(),
      enContent = enContent.normalized()
    )
  }

  def toProtocol: ModuleProtocol = {
    val m = metadata
    ModuleProtocol(
      Some(m.id),
      MetadataProtocol(
        m.title,
        m.abbrev,
        m.kind.id,
        m.ects,
        m.language.id,
        m.duration,
        m.season.id,
        m.workload,
        m.status.id,
        m.location.id,
        m.participants,
        m.relation.map(r => ModuleRelationProtocol(r.children.map(_.id))),
        m.responsibilities.moduleManagement.map(_.id),
        m.responsibilities.lecturers.map(_.id),
        ModuleAssessmentMethodsProtocol(
          m.assessmentMethods.mandatory.map(e =>
            ModuleAssessmentMethodEntryProtocol(e.method.id, e.percentage, e.precondition.map(_.id))
          )
        ),
        Examiner(m.examiner.first.id, m.examiner.second.id),
        m.examPhases.map(_.id),
        ModulePrerequisites.toProtocol(m.prerequisites),
        ModulePOProtocol(
          m.pos.mandatory.map(e =>
            ModulePOMandatoryProtocol(
              e.po.id,
              e.specialization.map(_.id),
              e.recommendedSemester,
              e.recommendedSemesterPartTime
            )
          ),
          m.pos.optional.map(e =>
            ModulePOOptionalProtocol(
              e.po.id,
              e.specialization.map(_.id),
              e.instanceOf.id,
              e.partOfCatalog,
              e.recommendedSemester
            )
          )
        ),
        m.attendanceRequirement,
        m.assessmentPrerequisite
      ),
      deContent,
      enContent
    )
  }
}

object Module {
  given Writes[Module] = Json.writes
}
