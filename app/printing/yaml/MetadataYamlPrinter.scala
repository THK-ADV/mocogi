package printing.yaml

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import cats.data.NonEmptyList
import cats.Order
import models.*
import parsing.metadata.*
import parsing.types.ModuleParticipants
import printer.Printer
import printer.Printer.always
import printer.Printer.newline
import printer.Printer.prefix

@Singleton
final class MetadataYamlPrinter @Inject() {

  def printer(versionScheme: VersionScheme): Printer[(UUID, MetadataProtocol)] =
    Printer {
      case ((id, metadata), input) =>
        opener(versionScheme)
          .skip(this.id(id))
          .skip(title(metadata.title))
          .skip(abbreviation(metadata.abbrev))
          .skip(moduleType(metadata.moduleType))
          .skipOpt(metadata.moduleRelation.map(moduleRelation))
          .skip(ects(metadata.ects))
          .skip(language(metadata.language))
          .skip(duration(metadata.duration))
          .skip(frequency(metadata.season))
          .skip(
            responsibilities(
              metadata.moduleManagement,
              metadata.lecturers
            )
          )
          .skipOpt(
            NonEmptyList
              .fromList(metadata.assessmentMethods.mandatory)
              .map(assessmentMethodsMandatory)
          )
          .skip(examiner(metadata.examiner))
          .skip(examPhases(metadata.examPhases))
          .skip(workload(metadata.workload))
          .skipOpt(
            metadata.prerequisites.recommended.map(recommendedPrerequisites)
          )
          .skipOpt(
            metadata.prerequisites.required.map(requiredPrerequisites)
          )
          .skip(status(metadata.status))
          .skip(location(metadata.location))
          .skipOpt(NonEmptyList.fromList(metadata.po.mandatory).map(poMandatory))
          .skipOpt(NonEmptyList.fromList(metadata.po.optional).map(poOptional))
          .skipOpt(metadata.participants.map(participants))
          .skipOpt(metadata.attendanceRequirement.map(attendanceRequirement))
          .skipOpt(metadata.assessmentPrerequisite.map(assessmentPrerequisite))
          .skip(closer())
          .print((), input)
    }

  private def line(text: String, depth: Int = 0) =
    prefix("  " * depth + text).skip(newline)

  private def entry(key: String, value: String, depth: Int = 0) = line(s"$key: $value", depth)

  def opener(versionScheme: VersionScheme) =
    prefix("---")
      .skip(this.versionScheme(versionScheme))
      .skip(newline)

  def closer() = prefix("---")

  def versionScheme(versionScheme: VersionScheme) = prefix(s"v${versionScheme.number}${versionScheme.label}")

  def moduleRelation(r: ModuleRelationProtocol) =
    line("relation:").skip(list("children", r.children, "module.", 1))

  private def list[A: Order](key: String, values: NonEmptyList[A], valuePrefix: String, depth: Int) =
    if values.tail.isEmpty then entry(key, s"$valuePrefix${values.head}", depth)
    else
      line(s"$key:", depth).skip(
        values.sorted.map(value => line(s"- $valuePrefix$value", depth + 1)).reduceLeft(_.skip(_))
      )

  def examiner(e: Examiner.ID) =
    entry(ExaminerParser.firstKey, ExaminerParser.prefix + e.first)
      .skip(entry(ExaminerParser.secondKey, ExaminerParser.prefix + e.second))

  def examPhases(xs: NonEmptyList[String]) = list(ExamPhaseParser.key, xs, ExamPhaseParser.prefix, 0)

  def moduleType(moduleType: String) = entry(ModuleTypeParser.key, ModuleTypeParser.prefix + moduleType)

  def abbreviation(abbrev: String) = entry(THKV1Parser.abbreviationKey, abbrev)

  def title(title: String) = entry(THKV1Parser.titleKey, title)

  def id(value: UUID) = entry(THKV1Parser.idKey, value.toString)

  def ects(value: Double) = entry(ModuleECTSParser.key, value.toString)

  def language(value: String) = entry(ModuleLanguageParser.key, ModuleLanguageParser.prefix + value)

  def duration(value: Int) = entry(THKV1Parser.durationKey, value.toString)

  def frequency(value: String) = entry(ModuleSeasonParser.key, ModuleSeasonParser.prefix + value)

  def responsibilities(moduleManagement: NonEmptyList[String], lecturers: NonEmptyList[String]) =
    line(s"${ModuleResponsibilitiesParser.key}:")
      .skip(list(ModuleResponsibilitiesParser.moduleManagementKey, moduleManagement, "person.", 1))
      .skip(list(ModuleResponsibilitiesParser.lecturersKey, lecturers, "person.", 1))

  def assessmentMethodsMandatory(value: NonEmptyList[ModuleAssessmentMethodEntryProtocol]) = {
    import ModuleAssessmentMethodParser.*
    line(s"$mandatoryKey:").skip(
      value
        .sortBy(_.method)
        .map { method =>
          entry("- method", assessmentPrefix + method.method, 1)
            .skipOpt(method.percentage.map(d => entry("percentage", d.toString, 2)))
            .skipOpt(NonEmptyList.fromList(method.precondition).map(list(preconditionKey, _, assessmentPrefix, 2)))
        }
        .reduceLeft(_.skip(_))
    )
  }

  def workload(workload: ModuleWorkload) = {
    import ModuleWorkloadParser.*
    line(s"$key:")
      .skip(entry(lectureKey, workload.lecture.toString, 1))
      .skip(entry(seminarKey, workload.seminar.toString, 1))
      .skip(entry(practicalKey, workload.practical.toString, 1))
      .skip(entry(exerciseKey, workload.exercise.toString, 1))
      .skip(entry(projectSupervisionKey, workload.projectSupervision.toString, 1))
      .skip(entry(projectWorkKey, workload.projectWork.toString, 1))
  }

  private def prerequisites(key: String, value: ModulePrerequisiteEntryProtocol) = {
    import ModulePrerequisitesParser.*
    if value.text.isEmpty && value.modules.isEmpty then always[Unit]()
    else
      line(s"$key:")
        .skipOpt(Option.when(value.text.nonEmpty)(entry(textKey, value.text, 1)))
        .skipOpt(NonEmptyList.fromList(value.modules).map(list(modulesKey, _, modulesPrefix, 1)))
  }

  def recommendedPrerequisites(value: ModulePrerequisiteEntryProtocol) =
    prerequisites(ModulePrerequisitesParser.recommendedKey, value)

  def requiredPrerequisites(value: ModulePrerequisiteEntryProtocol) =
    prerequisites(ModulePrerequisitesParser.requiredKey, value)

  def status(value: String) = entry(ModuleStatusParser.key, ModuleStatusParser.prefix + value)

  def location(value: String) = entry(ModuleLocationParser.key, ModuleLocationParser.prefix + value)

  def participants(value: ModuleParticipants) = {
    import ModuleParticipantsParser.*
    line(s"$key:")
      .skip(entry(minKey, value.min.toString, 1))
      .skip(entry(maxKey, value.max.toString, 1))
  }

  private def studyProgram(po: String, spec: Option[String]) = {
    import ModulePOParser.*
    entry(s"- $studyProgramKey", studyProgramPrefix + spec.fold(po)(id => s"$po.$id"), 1)
  }

  private def recommendedSemester(semesters: List[Int]) =
    NonEmptyList.fromList(semesters).map(list(ModulePOParser.recommendedSemesterKey, _, "", 2))

  def poMandatory(value: NonEmptyList[ModulePOMandatoryProtocol]) = {
    import ModulePOParser.*
    line(modulePOMandatoryKey).skip(
      value
        .sortBy(_.po)
        .map { po =>
          studyProgram(po.po, po.specialization)
            .skipOpt(recommendedSemester(po.recommendedSemester))
            .skipOpt(po.recommendedSemesterPartTime.map(s => entry(recommendedSemesterPartTimeKey, s.toString, 2)))
        }
        .reduceLeft(_.skip(_))
    )
  }

  def poOptional(value: NonEmptyList[ModulePOOptionalProtocol]) = {
    import ModulePOParser.*
    line(modulePOElectiveKey).skip(
      value
        .sortBy(_.po)
        .map { po =>
          studyProgram(po.po, po.specialization)
            .skip(entry(instanceOfKey, s"$modulePrefix${po.instanceOf}", 2))
            .skip(entry(partOfCatalogKey, po.partOfCatalog.toString, 2))
            .skipOpt(recommendedSemester(po.recommendedSemester))
        }
        .reduceLeft(_.skip(_))
    )
  }

  def attendanceRequirement(value: AttendanceRequirement) = {
    import AttendanceRequirementParser.*
    line(s"$key:")
      .skip(entry(minKey, value.min, 1))
      .skip(entry(reasonKey, value.reason, 1))
      .skip(entry(absenceKey, value.absence, 1))
  }

  def assessmentPrerequisite(value: AssessmentPrerequisite) = {
    import AssessmentPrerequisiteParser.*
    line(s"$key:")
      .skip(entry(modulesKey, value.modules, 1))
      .skip(entry(reasonKey, value.reason, 1))
  }
}
