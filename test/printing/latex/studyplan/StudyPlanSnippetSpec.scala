package printing.latex.studyplan

import java.util.Locale
import java.util.UUID

import cats.data.NonEmptyList
import models.*
import models.core.ExamPhases.ExamPhase
import models.core.IDLabel
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import parsing.types.ModuleContent
import play.api.i18n.DefaultMessagesApi
import play.api.i18n.Lang
import service.artifact.modulecatalog.ModuleCatalogGenericModuleOccurrence
import service.artifact.modulecatalog.ModuleCatalogModuleDistribution
import service.artifact.modulecatalog.ModuleCatalogSemesterSelection
import service.artifact.modulecatalog.ModuleCatalogStudyPlanConfig
import service.artifact.modulecatalog.ModuleCatalogWarning
import service.artifact.modulecatalog.StudyPlanSection

final class StudyPlanSnippetSpec extends AnyWordSpec with Matchers {

  private val currentPO = "po1"
  private val module1   = UUID.fromString("10000000-0000-0000-0000-000000000001")
  private val module2   = UUID.fromString("10000000-0000-0000-0000-000000000002")
  private val generic1  = UUID.fromString("10000000-0000-0000-0000-000000000003")

  private val messagesApi = new DefaultMessagesApi(
    Map(
      "de" -> Map(
        "latex.module_catalog.study_plan.headline"                        -> "Studienverlaufsplan",
        "latex.module_catalog.study_plan.alternative.headline"            -> "Alternativer Studienverlaufsplan",
        "latex.module_catalog.study_plan.sections"                        -> "Studienabschnitte",
        "latex.module_catalog.study_plan.semester_assignment"             -> "Leistungspunkte und Semesterzuordnung",
        "latex.module_catalog.study_plan.column.module"                   -> "Module",
        "latex.module_catalog.study_plan.column.pv"                       -> "PV",
        "latex.module_catalog.study_plan.column.cp"                       -> "CP",
        "latex.module_catalog.study_plan.pv.yes"                          -> "TN",
        "latex.module_catalog.study_plan.pv.no"                           -> "-",
        "latex.module_catalog.study_plan.footer.total"                    -> "Summe Leistungspunkte",
        "latex.module_catalog.study_plan.header.continuation"             -> "Studienverlaufsplan (fortgesetzt)",
        "latex.module_catalog.study_plan.alternative.header.continuation" -> "Alternativer Studienverlaufsplan (fortgesetzt)",
        "latex.module_catalog.study_plan.unassigned"                      -> "Nicht zugeordnet",
        "latex.module_catalog.study_plan.unassigned.explanation"          -> "Diesen Modulen wurde kein Semester zugeordnet",
        "latex.module_catalog.study_plan.section.unassigned"              -> "Weitere Module",
        "latex.module_catalog.study_plan.base"                            -> "Basisstudium",
        "latex.module_catalog.study_plan.specialization"                  -> "Schwerpunkt {0}"
      )
    )
  )

  private def emptyContent: ModuleContent = ModuleContent("", "", "", "", "")

  private def protocol(
      id: UUID,
      title: String,
      moduleType: String = "module",
      mandatory: List[ModulePOMandatoryProtocol]
  ): ModuleProtocol =
    ModuleProtocol(
      Some(id),
      MetadataProtocol(
        title,
        title.take(3).toUpperCase,
        moduleType,
        5.0,
        "de",
        1,
        "ws",
        ModuleWorkload(0, 0, 0, 0, 0, 0),
        "active",
        "gm",
        None,
        None,
        NonEmptyList.one("nn"),
        NonEmptyList.one("nn"),
        ModuleAssessmentMethodsProtocol(List(ModuleAssessmentMethodEntryProtocol("exam", None, Nil))),
        Examiner.NN,
        NonEmptyList.one(ExamPhase.none.id),
        ModulePrerequisitesProtocol(None, None),
        ModulePOProtocol(mandatory, Nil),
        None,
        None
      ),
      emptyContent,
      emptyContent
    )

  private def render(
      modules: Vector[ModuleProtocol],
      config: ModuleCatalogStudyPlanConfig = ModuleCatalogStudyPlanConfig.empty,
      specializations: List[IDLabel] = Nil,
      isPreview: Boolean = true
  ): (String, List[ModuleCatalogWarning]) = {
    val snippet = StudyPlanSnippet(
      currentPO,
      modules.map(module => module.id.get -> module.metadata),
      NonEmptyList.fromList(config.sections),
      config.semesterSelections,
      config.genericModuleOccurrences,
      config.partTimeGenericModuleOccurrences,
      specializations,
      isPreview,
      messagesApi,
      config.partTimeModuleDistributions
    )

    given lang: Lang = Lang(Locale.GERMANY)
    val builder      = new StringBuilder()
    snippet.print(using lang, builder)
    builder.toString -> snippet.warnings
  }

  private def occurrencesOf(value: String, needle: String): Int = value.sliding(needle.length).count(_ == needle)

  "StudyPlanSnippet" should {
    "use configured semester selections without fallback warnings" in {
      val module = protocol(
        module1,
        "Ambiguous Module",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(3, 5), None))
      )

      val (output, warnings) = render(
        Vector(module),
        ModuleCatalogStudyPlanConfig(Nil, List(ModuleCatalogSemesterSelection(module1, 5)), Nil)
      )

      output should include("Ambiguous Module")
      (output should not).include("3 & 4 & 5")
      warnings.map(_.code) should not contain "multiple_recommended_semesters"
    }

    "warn when multiple recommended semesters fall back to the minimum" in {
      val module = protocol(
        module1,
        "Ambiguous Module",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(3, 5), None))
      )

      val (_, warnings) = render(Vector(module))

      warnings.map(_.code) should contain("multiple_recommended_semesters")
    }

    "replace a generic module default row with configured duplicate occurrences" in {
      val module = protocol(
        generic1,
        "Generic Module",
        moduleType = "generic_module",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(5), None))
      )

      val (output, warnings) = render(
        Vector(module),
        ModuleCatalogStudyPlanConfig(
          Nil,
          Nil,
          List(ModuleCatalogGenericModuleOccurrence(generic1, 5, 2))
        )
      )

      occurrencesOf(output, s"\\hyperref[sec:${generic1.toString}]") shouldBe 3
      warnings.map(_.code) should not contain "generic_module_default_occurrence"
    }

    "warn when a generic module uses the default single occurrence" in {
      val module = protocol(
        generic1,
        "Generic Module",
        moduleType = "generic_module",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(5), None))
      )

      val (_, warnings) = render(Vector(module))

      warnings.map(_.code) should contain("generic_module_default_occurrence")
    }

    "render base and specialization tables separately" in {
      val base = protocol(
        module1,
        "Base Module",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(1), None))
      )
      val specialization = protocol(
        module2,
        "Specialization Module",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, Some("po1_spec"), List(2), None))
      )

      val (output, _) = render(
        Vector(base, specialization),
        specializations = List(IDLabel("po1_spec", "Data", "Data"))
      )

      output should include("Basisstudium")
      output should include("Schwerpunkt Data")
      output should include("Base Module")
      output should include("Specialization Module")
    }

    "keep duplicate generic rows when grouping into manual sections" in {
      val module = protocol(
        generic1,
        "Generic Module",
        moduleType = "generic_module",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(1), None))
      )

      val (output, _) = render(
        Vector(module),
        ModuleCatalogStudyPlanConfig(
          List(StudyPlanSection(1, "First Year")),
          Nil,
          List(ModuleCatalogGenericModuleOccurrence(generic1, 1, 2))
        )
      )

      occurrencesOf(output, s"\\hyperref[sec:${generic1.toString}]") shouldBe 3
    }

    "place modules by part-time semester in the alternative study plan" in {
      val module = protocol(
        module1,
        "Part Time Module",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(1), Some(4)))
      )

      val (output, warnings) = render(Vector(module))

      output should include("Studienverlaufsplan")
      output should include("Alternativer Studienverlaufsplan")
      output should include("Part Time Module")
      warnings.map(_.code) should not contain "missing_recommended_semester_part_time"
    }

    "preserve total credits when distributing a module across part-time semesters" in {
      val module = protocol(
        module1,
        "Distributed",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(1), Some(2)))
      )
      val config = ModuleCatalogStudyPlanConfig.empty.copy(
        partTimeModuleDistributions = List(ModuleCatalogModuleDistribution(module1, List(2, 3, 5)))
      )

      val (output, _) = render(Vector(module), config, isPreview = false)

      output should include("Alternativer Studienverlaufsplan")
      output should include("\\textbf{5} & 1,67 & 1,67 &  & 1,66")
    }

    "omit an empty alternative plan in publications while keeping its warnings" in {
      val module = protocol(
        module1,
        "Full Time Only",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(1), None))
      )

      val (output, warnings) = render(Vector(module), isPreview = false)

      output should include("Full Time Only")
      (output should not).include("Alternativer Studienverlaufsplan")
      (output should not).include("\\begin{landscape}")
      warnings.map(_.code) should contain("missing_recommended_semester_part_time")
    }

    "omit headings and page breaks when neither published plan has an assigned module" in {
      val module =
        protocol(module1, "Unassigned", mandatory = List(ModulePOMandatoryProtocol(currentPO, None, Nil, None)))

      val (output, warnings) = render(Vector(module), isPreview = false)

      output shouldBe empty
      (warnings.map(_.code) should contain)
        .allOf("missing_recommended_semester", "missing_recommended_semester_part_time")
    }

    "warn when part-time recommended semester is missing" in {
      val module = protocol(
        module1,
        "Missing Part Time",
        mandatory = List(ModulePOMandatoryProtocol(currentPO, None, List(1), None))
      )

      val (output, warnings) = render(Vector(module))

      output should include("Alternativer Studienverlaufsplan")
      output should include("Nicht zugeordnet")
      warnings.map(_.code) should contain("missing_recommended_semester_part_time")
    }
  }
}
