package printing.latex.studyplan

import java.util.UUID

import cats.data.NonEmptyList
import models.core.IDLabel
import models.MetadataProtocol
import models.ModulePOMandatoryProtocol
import play.api.i18n.Lang
import play.api.i18n.MessagesApi
import printing.fmtDouble
import printing.latex.escape
import printing.latex.snippet.LatexContentSnippet
import service.artifact.modulecatalog.ModuleCatalogGenericModuleOccurrence
import service.artifact.modulecatalog.ModuleCatalogModuleDistribution
import service.artifact.modulecatalog.ModuleCatalogSemesterSelection
import service.artifact.modulecatalog.ModuleCatalogWarning
import service.artifact.modulecatalog.StudyPlanSection

final class StudyPlanSnippet(
    currentPO: String,
    // child modules are excluded by the caller, otherwise their credits would count twice
    modules: Vector[(UUID, MetadataProtocol)],
    sections: Option[NonEmptyList[StudyPlanSection]],
    semesterSelections: List[ModuleCatalogSemesterSelection],
    genericModuleOccurrences: List[ModuleCatalogGenericModuleOccurrence],
    partTimeGenericModuleOccurrences: List[ModuleCatalogGenericModuleOccurrence],
    specializations: List[IDLabel],
    isPreview: Boolean,
    messages: MessagesApi,
    partTimeModuleDistributions: List[ModuleCatalogModuleDistribution] = Nil,
) extends LatexContentSnippet {

  private case class StudyPlanCandidate(
      id: UUID,
      metadata: MetadataProtocol,
      mandatoryPO: ModulePOMandatoryProtocol
  )

  private case class StudyPlanModule(id: UUID, title: String, hasPrecondition: Boolean, credits: Double)

  private case class Assignment(semester: Int, module: StudyPlanModule)

  private case class StudyPlanTable(
      specialization: Option[IDLabel],
      entries: Vector[Assignment],
      unassignedEntries: Vector[StudyPlanModule],
      sections: Option[NonEmptyList[StudyPlanSection]],
      warnings: Vector[ModuleCatalogWarning]
  ) {
    def visible: Boolean = entries.nonEmpty || (isPreview && unassignedEntries.nonEmpty)
  }

  private case class StudyPlanContext(
      partTime: Boolean,
      headlineKey: String,
      continuationKey: String,
      sections: Option[NonEmptyList[StudyPlanSection]],
      selectedSemesters: Map[UUID, Int],
      occurrencesByModule: Map[UUID, List[ModuleCatalogGenericModuleOccurrence]],
      distributionsByModule: Map[UUID, List[Int]]
  )

  private val defaultContext = StudyPlanContext(
    partTime = false,
    headlineKey = "latex.module_catalog.study_plan.headline",
    continuationKey = "latex.module_catalog.study_plan.header.continuation",
    sections = sections,
    selectedSemesters = semesterSelections.map(s => s.moduleId -> s.selectedSemester).toMap,
    occurrencesByModule = genericModuleOccurrences.groupBy(_.moduleId),
    distributionsByModule = Map.empty
  )

  private val alternativeContext = StudyPlanContext(
    partTime = true,
    headlineKey = "latex.module_catalog.study_plan.alternative.headline",
    continuationKey = "latex.module_catalog.study_plan.alternative.header.continuation",
    sections = None,
    selectedSemesters = Map.empty,
    occurrencesByModule = partTimeGenericModuleOccurrences.groupBy(_.moduleId),
    distributionsByModule = partTimeModuleDistributions.map(d => d.moduleId -> d.semesters).toMap
  )

  private val defaultTables     = tablesOf(defaultContext)
  private val alternativeTables = tablesOf(alternativeContext)

  val warnings: List[ModuleCatalogWarning] =
    (defaultTables ++ alternativeTables).flatMap(_.warnings)

  private def tablesOf(context: StudyPlanContext): List[StudyPlanTable] =
    if specializations.nonEmpty then
      studyPlanTable(context, None, None) :: specializations
        .sortBy(_.deLabel)
        .map(specialization => studyPlanTable(context, Some(specialization), None))
    else List(studyPlanTable(context, None, context.sections))

  private def mandatoryPO(
      pos: List[ModulePOMandatoryProtocol],
      specialization: Option[String]
  ): Option[ModulePOMandatoryProtocol] = {
    val potentialPOs = pos.filter(p => p.po == currentPO && p.specialization == specialization)
    if potentialPOs.size == 1 then Some(potentialPOs.head) else None
  }

  private def hasPrecondition(m: MetadataProtocol): Boolean = m.assessmentPrerequisite.exists(_.modules.nonEmpty)

  private def warning(code: String, message: String, moduleId: UUID): ModuleCatalogWarning =
    ModuleCatalogWarning(code, message, Some(moduleId))

  private def selectedOrDefaultSemester(
      context: StudyPlanContext,
      candidate: StudyPlanCandidate
  ): (Option[Int], Vector[ModuleCatalogWarning]) =
    if context.partTime then
      candidate.mandatoryPO.recommendedSemesterPartTime match {
        case Some(semester) =>
          Some(semester) -> Vector.empty
        case None =>
          None -> Vector(
            warning(
              "missing_recommended_semester_part_time",
              "Mandatory module has no part-time recommended semester and is not assigned in the alternative study plan.",
              candidate.id
            )
          )
      }
    else {
      val recommendedSemesters = candidate.mandatoryPO.recommendedSemester.distinct.sorted
      context.selectedSemesters.get(candidate.id) match {
        case Some(selected) =>
          Some(selected) -> Vector.empty
        case None if recommendedSemesters.nonEmpty =>
          val selected = recommendedSemesters.head
          val warnings =
            if recommendedSemesters.size > 1 then
              Vector(
                warning(
                  "multiple_recommended_semesters",
                  s"Module has multiple recommended semesters ${recommendedSemesters.mkString(", ")}; using $selected in the study plan.",
                  candidate.id
                )
              )
            else Vector.empty
          Some(selected) -> warnings
        case None =>
          None -> Vector(
            warning(
              "missing_recommended_semester",
              "Mandatory module has no recommended semester and is not assigned in the study plan.",
              candidate.id
            )
          )
      }
    }

  private def genericDefaultWarning(
      context: StudyPlanContext,
      candidate: StudyPlanCandidate
  ): Option[ModuleCatalogWarning] =
    Option.when(candidate.metadata.isGeneric && !context.occurrencesByModule.contains(candidate.id))(
      warning(
        "generic_module_default_occurrence",
        "Generic module uses one default study-plan occurrence; configure genericModuleOccurrences to change this.",
        candidate.id
      )
    )

  private def studyPlanTable(
      context: StudyPlanContext,
      specialization: Option[IDLabel],
      tableSections: Option[NonEmptyList[StudyPlanSection]]
  ): StudyPlanTable = {
    val candidates = modules.flatMap {
      case (id, m) =>
        mandatoryPO(m.po.mandatory, specialization.map(_.id)).map(StudyPlanCandidate(id, m, _))
    }
    val (rows, rowWarnings)    = candidates.map(rowsOf(context, _)).unzip
    val (unassigned, assigned) = rows.flatten.partitionMap(identity)

    StudyPlanTable(
      specialization,
      assigned.sortBy(a => (a.semester, a.module.title)),
      unassigned.sortBy(_.title),
      tableSections,
      rowWarnings.flatten
    )
  }

  private def distributedCredits(total: Double, count: Int): Vector[Double] = {
    val cents              = (BigDecimal(total).setScale(2, BigDecimal.RoundingMode.HALF_UP) * 100).toInt
    val (share, remainder) = cents / count -> cents % count
    Vector.tabulate(count)(i => (BigDecimal(share + (if i < remainder then 1 else 0)) / 100).toDouble)
  }

  private def fmtCredits(credits: Double): String =
    fmtDouble(BigDecimal(credits).setScale(2, BigDecimal.RoundingMode.HALF_UP).toDouble)

  /** One row per planned occurrence of the module, or a single unassigned row if no semester applies. */
  private def rowsOf(
      context: StudyPlanContext,
      candidate: StudyPlanCandidate
  ): (Vector[Either[StudyPlanModule, Assignment]], Vector[ModuleCatalogWarning]) = {
    val metadata           = candidate.metadata
    val module             = StudyPlanModule(candidate.id, metadata.title, hasPrecondition(metadata), metadata.ects)
    val occurrences        = if metadata.isGeneric then context.occurrencesByModule.getOrElse(candidate.id, Nil) else Nil
    def row(semester: Int) = Right(Assignment(semester, module))

    if occurrences.nonEmpty then
      occurrences.toVector.flatMap(occurrence => Vector.fill(occurrence.count)(row(occurrence.semester))) ->
        Vector.empty
    else if context.distributionsByModule.contains(candidate.id) then {
      val semesters = context.distributionsByModule(candidate.id)
      semesters.toVector.zip(distributedCredits(metadata.ects, semesters.size)).map { (semester, credits) =>
        Right(Assignment(semester, module.copy(credits = credits)))
      } -> Vector.empty
    } else {
      val (semester, warnings) = selectedOrDefaultSemester(context, candidate)
      Vector(semester.toRight(module).map(Assignment(_, module))) ->
        warnings.appendedAll(semester.flatMap(_ => genericDefaultWarning(context, candidate)))
    }
  }

  private def groupIntoSections(
      entries: Vector[Assignment],
      sections: NonEmptyList[StudyPlanSection]
  ): List[(StudyPlanSection, Vector[Assignment])] =
    sections
      .sortBy(_.lastSemester)
      .foldLeft((List.empty[(StudyPlanSection, Vector[Assignment])], 0)) {
        case ((acc, previousLastSemester), section) =>
          val sectionEntries =
            entries.filter(entry => previousLastSemester < entry.semester && entry.semester <= section.lastSemester)
          val nextAcc =
            if sectionEntries.nonEmpty then acc.appended((section, sectionEntries))
            else acc
          (nextAcc, section.lastSemester)
      }
      ._1

  private def studyPlanColumnSpec(semesters: Range, partTime: Boolean): String = {
    val semesterCount = semesters.size
    val columnCount   = semesterCount + 3
    val pvWidth       = "0.04\\linewidth"
    val cpWidth       = "0.045\\linewidth"
    val semesterWidth = if partTime then "0.04\\linewidth" else "0.055\\linewidth"
    val fixedWidths   = Seq(pvWidth, cpWidth)
      .appendedAll(List.fill(semesterCount)(semesterWidth))
      .map(width => s" - $width")
      .mkString
    val tableSpacing    = s" - ${2 * columnCount}\\tabcolsep - ${columnCount + 1}\\arrayrulewidth"
    val moduleWidth     = s"\\dimexpr\\linewidth$fixedWidths$tableSpacing\\relax"
    val moduleColumn    = s">{\\raggedright\\arraybackslash}p{$moduleWidth}"
    val pvColumn        = s">{\\centering\\arraybackslash}p{$pvWidth}"
    val cpColumn        = s">{\\centering\\arraybackslash}p{$cpWidth}"
    val semesterColumns = semesters
      .map { semester =>
        val color = if semester % 2 == 1 then "\\columncolor{gray!12}" else ""
        s">{$color\\centering\\arraybackslash}p{$semesterWidth}"
      }

    (Seq(moduleColumn, pvColumn, cpColumn) ++ semesterColumns).mkString("|", "|", "|")
  }

  private def tableHeader(semesters: Range)(using lang: Lang): String = {
    val semesterCount   = semesters.size
    val semesterHeaders = semesters.mkString(" & ")

    s"""\\hline
       |\\multicolumn{3}{|l|}{\\textbf{${messages("latex.module_catalog.study_plan.sections")}}} & \\multicolumn{$semesterCount}{c|}{\\textbf{${messages("latex.module_catalog.study_plan.semester_assignment")}}} \\\\
       |\\hline
       |\\textbf{${messages("latex.module_catalog.study_plan.column.module")}} & \\textbf{${messages("latex.module_catalog.study_plan.column.pv")}} & \\textbf{${messages("latex.module_catalog.study_plan.column.cp")}} & $semesterHeaders \\\\
       |\\hline
       |""".stripMargin
  }

  private def moduleCells(module: StudyPlanModule)(using lang: Lang): String = {
    val pv =
      if module.hasPrecondition then messages("latex.module_catalog.study_plan.pv.yes")
      else messages("latex.module_catalog.study_plan.pv.no")
    s"\\hyperref[sec:${module.id}]{${escape(module.title)}} & $pv & ${fmtCredits(module.credits)}"
  }

  private def printSectionRow(
      headline: String,
      entries: Vector[Assignment],
      semesters: Range
  )(using builder: StringBuilder): Unit = {
    val emptySemesterCells = semesters.map(_ => "").mkString(" & ")
    builder.append(
      s"\\rowcolor{black}\\textcolor{white}{\\textbf{${escape(headline)}}} & & \\textcolor{white}{\\textbf{${fmtCredits(entries.iterator.map(_.module.credits).sum)}}} & $emptySemesterCells \\\\*\n"
    )
  }

  private def printModuleRow(entry: Assignment, semesters: Range)(using lang: Lang, builder: StringBuilder): Unit = {
    val semesterCredits = semesters
      .map(semester => if semester == entry.semester then fmtCredits(entry.module.credits) else "")
      .mkString(" & ")
    builder.append(s"${moduleCells(entry.module)} & $semesterCredits \\\\\n")
  }

  private def printFooterRow(entries: Vector[Assignment], semesters: Range)(
      using lang: Lang,
      builder: StringBuilder
  ): Unit = {
    val totals         = entries.groupMapReduce(_.semester)(_.module.credits)(_ + _)
    val semesterTotals = semesters
      .map { semester =>
        val sum = totals.getOrElse(semester, 0.0)
        if sum > 0 then fmtCredits(sum) else ""
      }
      .mkString(" & ")

    builder.append(
      s"\\hline\n\\rowcolor{gray!20}\\textbf{${messages("latex.module_catalog.study_plan.footer.total")}} & & \\textbf{${fmtCredits(entries.iterator.map(_.module.credits).sum)}} & $semesterTotals \\\\\n"
    )
  }

  private def printUnassignedModules(
      modules: Vector[StudyPlanModule]
  )(using lang: Lang, builder: StringBuilder): Unit = {
    builder.append(
      s"""\\vspace{1em}
         |\\begin{tabular}{${studyPlanColumnSpec(0 until 0, partTime = false)}}
         |\\hline
         |\\rowcolor{black}\\textcolor{white}{\\textbf{${messages("latex.module_catalog.study_plan.unassigned")}}} & & \\textcolor{white}{\\textbf{${fmtCredits(modules.map(_.credits).sum)}}} \\\\*
         |\\hline
         |\\textbf{${messages("latex.module_catalog.study_plan.column.module")}} & \\textbf{${messages("latex.module_catalog.study_plan.column.pv")}} & \\textbf{${messages("latex.module_catalog.study_plan.column.cp")}} \\\\
         |\\hline
         |""".stripMargin
    )
    modules.foreach(module => builder.append(s"${moduleCells(module)} \\\\\n"))
    builder.append(
      s"""\\hline
         |\\end{tabular}
         |\\vspace{1em}
         |\\textit{${messages("latex.module_catalog.study_plan.unassigned.explanation")}}
         |""".stripMargin
    )
  }

  /** Tables are only labelled when the PO has specializations and therefore shows more than one table. */
  private def headline(table: StudyPlanTable)(using lang: Lang): Option[String] =
    Option.when(specializations.nonEmpty)(
      table.specialization.fold(messages("latex.module_catalog.study_plan.base"))(specialization =>
        messages("latex.module_catalog.study_plan.specialization", specialization.deLabel)
      )
    )

  private def printStudyPlan(
      context: StudyPlanContext,
      table: StudyPlanTable,
      semesters: Range
  )(using lang: Lang, builder: StringBuilder): Unit = {
    val columns             = studyPlanColumnSpec(semesters, context.partTime)
    val columnCount         = semesters.size + 3
    val header              = tableHeader(semesters)
    val continuationMessage = messages(context.continuationKey)

    builder.append(
      s"""\\begingroup
         |\\small
         |\\setlength{\\tabcolsep}{3pt}
         |\\setlength{\\extrarowheight}{1pt}
         |\\rowcolors{3}{white}{gray!6}
         |\\begin{tabularx}{\\linewidth}{$columns}
         |$header
         |\\endfirsthead
         |\\multicolumn{$columnCount}{l}{\\textit{$continuationMessage}} \\\\
         |$header
         |\\endhead
         |\\hline
         |\\endfoot
         |\\hline
         |\\endlastfoot
         |""".stripMargin
    )

    table.sections match {
      case Some(sections) =>
        val groupedEntries = groupIntoSections(table.entries, sections)
        groupedEntries.foreach {
          case (section, entries) =>
            printSectionRow(section.headline, entries, semesters)
            entries.foreach(printModuleRow(_, semesters))
        }
        val groupedEntryRows      = groupedEntries.flatMap(_._2)
        val entriesWithoutSection = table.entries.diff(groupedEntryRows)
        if entriesWithoutSection.nonEmpty then {
          printSectionRow(
            messages("latex.module_catalog.study_plan.section.unassigned"),
            entriesWithoutSection,
            semesters
          )
          entriesWithoutSection.foreach(printModuleRow(_, semesters))
        }
      case None =>
        var currentSemester = semesters.start
        for (entry <- table.entries) {
          if entry.semester > currentSemester then {
            builder.append("\\hline\n")
            currentSemester = entry.semester
          }
          printModuleRow(entry, semesters)
        }
    }

    printFooterRow(table.entries, semesters)

    builder.append(
      """\end{tabularx}
        |\endgroup
        |""".stripMargin
    )
  }

  private def printStudyPlans(
      context: StudyPlanContext,
      tables: List[StudyPlanTable]
  )(using lang: Lang, builder: StringBuilder): Unit = {
    builder.append(s"\\section{${messages(context.headlineKey)}}\n")
    tables.foreach { table =>
      headline(table).foreach(text => builder.append(s"\\subsection*{${escape(text)}}\n"))
      if table.entries.nonEmpty then
        printStudyPlan(context, table, table.entries.head.semester to table.entries.last.semester)
      if isPreview && table.unassignedEntries.nonEmpty then printUnassignedModules(table.unassignedEntries)
    }
  }

  override def print(using lang: Lang, builder: StringBuilder): Unit = {
    val default     = defaultTables.filter(_.visible)
    val alternative = alternativeTables.filter(_.visible)
    if default.nonEmpty then printStudyPlans(defaultContext, default)
    if alternative.nonEmpty then {
      builder.append("\\clearpage\n\\begin{landscape}\n")
      printStudyPlans(alternativeContext, alternative)
      builder.append("\\end{landscape}\n")
    }
    if default.nonEmpty || alternative.nonEmpty then builder.append("\\newpage\n")
  }
}
