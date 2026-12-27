package printing.latex

import java.time.format.DateTimeFormatter
import java.time.LocalDate
import java.util.regex.Matcher
import java.util.UUID

import scala.collection.mutable

import cats.data.NonEmptyList
import models.*
import models.core.*
import play.api.i18n.Lang
import play.api.i18n.MessagesApi
import play.api.Logging
import printing.fmtDouble
import printing.fmtIdentity
import printing.latex.snippet.LatexContentSnippet
import printing.LocalizedStrings

private enum RenderingContext {
  case Mandatory
  case Elective
  case FieldOfStudy(po: String)
}

/**
 * Style from: https://www.overleaf.com/learn/latex/Page_size_and_margins
 */
final class ModuleCatalogLatexPrinter(
    printer: MarkdownLatexPrinter,
    messages: MessagesApi,
    semester: Option[Semester],
    pos: Seq[StudyProgramView],
    currentPO: PO,
    modulesInPO: Vector[(ModuleProtocol, LocalDate)],
    children: Vector[(ModuleProtocol, LocalDate)],
    payload: Payload,
    latexSnippets: List[LatexContentSnippet],
    postTitleSnippets: List[LatexContentSnippet]
)(using lang: Lang)
    extends Logging {

  private val builder = new StringBuilder()

  private def newPage = builder.append("\\newpage\n")

  private def nameRef(id: UUID) = s"\\nameref{sec:$id}"

  private val localDatePattern = DateTimeFormatter.ofPattern("dd.MM.yyyy", lang.locale)

  private val consumedModules = mutable.HashSet.empty[UUID]

  /** Every module printed by this catalog: the modules of the PO plus the children rendered inside them. */
  private val printedModules = modulesInPO ++ children

  private val printedModulesById = printedModules.flatMap { module =>
    module._1.id.map(_ -> module)
  }.toMap

  private def isPreview = semester.isEmpty

  private val strings = new LocalizedStrings(messages)

  /** Prefer live modules over newly created ones with the same id. */
  private val modulesById  = payload.modules.reverseIterator.map(m => m.id -> m).toMap
  private val programsById = payload.studyPrograms.iterator.map(p => p.fullPoId.id -> p).toMap
  private val methodsById  = payload.assessmentMethods.iterator.map(m => m.id -> m).toMap

  /** People first, then groups, then unknown identities. */
  private val sortedPeople = payload.people.sortBy {
    case p: Identity.Person  => (1, p.lastname, p.firstname)
    case g: Identity.Group   => (2, g.id, "")
    case u: Identity.Unknown => (3, u.id, "")
  }

  private def moduleLabel(id: UUID): Option[String] =
    if printedModulesById.contains(id) then Some(nameRef(id))
    else modulesById.get(id).map(m => escape(m.title))

  private def currentModuleType(m: MetadataProtocol, parent: Option[UUID], context: RenderingContext) =
    context match {
      case RenderingContext.Mandatory | RenderingContext.FieldOfStudy(_) =>
        parent match {
          case Some(parent) => s"Teilmodul von ${nameRef(parent)}"
          case None         =>
            m.moduleRelation match {
              case Some(relation) =>
                val submodules = relation.children.map(nameRef).toList.mkString(", ")
                s"Obermodul von $submodules"
              case None => "Pflichtmodul"
            }
        }
      case RenderingContext.Elective =>
        val genericModules = m.po.optional.filter(_.po == currentPO.id).map(_.instanceOf).distinct.flatMap(moduleLabel)
        if genericModules.isEmpty then "Wahlmodul"
        else s"Wahlmodul (${genericModules.mkString(", ")})"
    }

  def print(): StringBuilder = {
    builder.append("\\documentclass[11pt, oneside]{article}")
    packages()
    commands()
    headlineFormats()
    builder.append(s"""
                      |\\begin{document}
                      |\\selectlanguage{${strings.languagePackage}}""".stripMargin)
    title()
    if postTitleSnippets.nonEmpty then {
      newPage
      postTitleSnippets.foreach(_.print(using lang, builder))
    }
    newPage
    builder.append("\\tableofcontents\n")
    newPage
    latexSnippets.foreach(_.print(using lang, builder))
    printModules("Module", RenderingContext.Mandatory) { po =>
      po.mandatory.exists(p => p.po == currentPO.id && p.specialization.isEmpty)
    }
    pos.flatMap(_.specialization).sortBy(_.deLabel).foreach { spec =>
      printModules(s"Module im Schwerpunkt ``${escape(spec.deLabel)}''", RenderingContext.FieldOfStudy(spec.id)) { po =>
        po.mandatory.exists(p => p.po == currentPO.id && p.specialization.contains(spec.id))
      }
    }
    printModules("Wahlmodule", RenderingContext.Elective)(_.optional.exists(_.po == currentPO.id))
    assumeConsumption()
    builder.append("\\end{document}")
  }

  private def assumeConsumption(): Unit = {
    val errs = printedModules.flatMap(_._1.id).filterNot(consumedModules.contains)
    if errs.nonEmpty then {
      logger.error(s"non consumed printModules: ${errs.toList}")
    }
  }

  private def recommendedSemesters(po: ModulePOProtocol, context: RenderingContext): List[Int] = {
    val semesters = context match {
      case RenderingContext.Mandatory        => po.mandatory.filter(_.po == currentPO.id).flatMap(_.recommendedSemester)
      case RenderingContext.Elective         => po.optional.filter(_.po == currentPO.id).flatMap(_.recommendedSemester)
      case RenderingContext.FieldOfStudy(id) => po.mandatory.filter(_.fullPo == id).flatMap(_.recommendedSemester)
    }
    semesters.distinct.sorted
  }

  /** Start each nonempty module group on a new page, with its first module directly below the heading. */
  private def printModules(sectionTitle: String, context: RenderingContext)(
      belongs: ModulePOProtocol => Boolean
  ): Unit = {
    val modules = modulesInPO
      .collect {
        case (m, date) if belongs(m.metadata.po) => (m, date, recommendedSemesters(m.metadata.po, context))
      }
      .sortBy { (m, _, semesters) => (semesters.headOption.getOrElse(Int.MaxValue), m.metadata.title) }

    if modules.nonEmpty then {
      newPage
      builder.append(s"\\section{$sectionTitle}\n")
      modules.foreach { (module, date, semesters) =>
        printModule(module, date, context, semesters, parent = None)
        newPage
        module.metadata.childIds
          .flatMap { id =>
            val child = printedModulesById.get(id)
            if child.isEmpty then
              logger.error(s"error while printing parent module ${module.id.get}: unable to find child module $id")
            child
          }
          .sortBy { (child, _) =>
            val po       = child.metadata.po
            val semester = po.mandatory
              .flatMap(_.recommendedSemester)
              .minOption
              .orElse(po.optional.flatMap(_.recommendedSemester).minOption)
            (semester.getOrElse(Int.MaxValue), child.metadata.title)
          }
          .foreach { (child, modified) =>
            printModule(child, modified, context, recommendedSemesters(child.metadata.po, context), parent = module.id)
            newPage
          }
      }
    }
  }

  private def title() = {
    val studyProgram      = pos.find(_.po.id == currentPO.id).get
    val titleLabel        = strings.headline
    val studyProgramLabel = s"${escape(strings.label(studyProgram))} PO ${studyProgram.po.version}"
    val degreeLabel       = escape(strings.description(studyProgram.degree))
    val semesterLabel     = semester.fold(strings.previewLabel)(s => s"\\LARGE ${strings.label(s)} ${s.year}")
    builder.append(
      s"""
         |\\begin{titlepage}
         |\\begin{figure}[h]
         |\\raggedleft
         |\\includegraphics[width=3cm]{./thk-logo.pdf}
         |\\end{figure}
         |\\vspace*{\\fill}
         |\\begin{center}
         |\\Huge $titleLabel \\\\ [1.5ex]
         |\\LARGE $studyProgramLabel \\\\ [1ex]
         |\\LARGE $degreeLabel \\\\ [1ex]
         |\\LARGE $semesterLabel \\\\ [4.5ex]
         |\\large Fakultät für Informatik und Ingenieurwissenschaften \\\\ [1.5ex]
         |\\large \\today
         |\\end{center}
         |\\vspace*{\\fill}
         |\\end{titlepage}
         |""".stripMargin
    )
  }

  private def packages() =
    builder
      .append("""
                |% packages
                |\usepackage[english, ngerman]{babel}
                |\usepackage[a4paper, left=2.5cm, right=2.5cm, top=2.5cm, bottom=2.5cm]{geometry}
                |\usepackage{graphicx} % include images
                |\usepackage[table]{xcolor} % table colors
                |\usepackage{array} % custom table columns
                |\usepackage{ltablex} % tables created with tabularx automatically gains longtable’s ability to break across pages
                |\usepackage{multirow} % tables with vertically merged cells generated by pandoc
                |\usepackage{pdflscape} % rotate landscape pages in the PDF
                |\usepackage{booktabs} % typographically correct horizontal rules for tables
                |\renewcommand{\arraystretch}{1.2}
                |\setlength{\LTcapwidth}{\textwidth} % allow long table captions to use the full text width and avoid unnecessary line breaks
                |\keepXColumns % lock the layout of flexible X columns so that multi-page tables stay aligned
                |\newcommand{\subsectiondivider}{% % imitates \midrule command
                |  \vspace{-.5em}
                |  \noindent\rule{\linewidth}{\lightrulewidth}%
                |  \vspace{-1.0em}
                |}
                |\usepackage[titles]{tocloft} % configure TOC columns while keeping the existing title style
                |\usepackage{hyperref} % support for hyperlinks
                |\usepackage{xurl} % line breaking in urls
                |\usepackage{titlesec}
                |\usepackage{fancyhdr} % customize the page header
                |\usepackage{parskip} % customize paragraph style
                |\usepackage{calc} % for calculating the width of the table
                |\usepackage{float} % for the H option of the figure environment""".stripMargin)
      .append(
        if isPreview then s"\n\\usepackage[colorspec=0.9,text=${strings.previewLabel}]{draftwatermark} % watermark"
        else ""
      )

  private def headlineFormats() =
    builder
      .append("""% compact headings; module content remains on separate lines even at deeper levels
                |\titleformat{\section}[hang]{\normalfont\LARGE\bfseries}{\thesection}{1em}{}
                |\titlespacing*{\section}{0pt}{2ex}{1.5ex}
                |\titleformat{\paragraph}[hang]{\normalfont\normalsize\bfseries}{\theparagraph}{1em}{}
                |\titlespacing*{\paragraph}{0pt}{3.25ex plus 1ex minus .2ex}{1.5ex plus .2ex}
                |\titleformat{\subparagraph}[hang]{\normalfont\normalsize\bfseries}{\thesubparagraph}{1em}{}
                |\titlespacing*{\subparagraph}{0pt}{3.25ex plus 1ex minus .2ex}{1.5ex plus .2ex}
                |""".stripMargin)

  private def commands() =
    builder
      .append(
        """
          |% commands and settings
          |\setcounter{tocdepth}{3} % include module groups, modules and child modules
          |\setcounter{secnumdepth}{3} % number sections, subsections and subsubsections
          |% Compact TOC: titles advance by 1.7em per level; number columns fit 99.99.99.
          |\cftsetindents{section}{0em}{1.8em}
          |\cftsetindents{subsection}{0.5em}{3em}
          |\cftsetindents{subsubsection}{1em}{4.2em}
          |\renewcommand{\cftsecpresnum}{\hfill}
          |\renewcommand{\cftsecaftersnum}{\enspace}
          |\renewcommand{\cftsubsecpresnum}{\hfill}
          |\renewcommand{\cftsubsecaftersnum}{\enspace}
          |\renewcommand{\cftsubsubsecpresnum}{\hfill}
          |\renewcommand{\cftsubsubsecaftersnum}{\enspace}
          |\providecommand{\tightlist}{\setlength{\itemsep}{0pt}\setlength{\parskip}{0pt}}
          |% customize the page style
          |\pagestyle{fancy}
          |\fancyhf{} % clear header and footer
          |\renewcommand{\headrulewidth}{0pt} % remove header rule
          |\fancyfoot[C]{\thepage} % add page number to the center of the footer
          |\setlength{\parindent}{0pt} % set paragraph indentation to zero
          |\setlength{\parskip}{0.5\baselineskip} % set vertical space between paragraphs
          |\setlength{\marginparwidth}{0pt} % no margin notes
          |\setlength{\marginparsep}{0pt} % no margin notes""".stripMargin
      )

  private val contentHeading = """(?m)^\\(subsubsection|paragraph|subparagraph)\{([^}]*)\}""".r

  /**
   * Content headings stay unnumbered and out of the TOC, below the module or child-module heading. The first one moves
   * closer to the table above it, the others are separated by a horizontal line.
   */
  private def rewriteContentHeadings(origin: String): String =
    contentHeading.replaceAllIn(
      origin,
      m => {
        val name   = m.group(2)
        val prefix =
          if name == strings.learningOutcomeModuleCatalogLabel then "\\vspace{-2em}\n"
          else if name == strings.moduleContentModuleCatalogLabel ||
            name == strings.teachingAndLearningMethodsModuleCatalogLabel ||
            name == strings.recommendedReadingModuleCatalogLabel
          then "\\subsectiondivider\n"
          else ""
        Matcher.quoteReplacement(s"$prefix\\${m.group(1)}*{$name}")
      }
    )

  /** Prints a table over the full text width with a fixed first column and a second one that takes the remaining space. */
  private def printTable(topRule: String, bottomRule: String, rows: Seq[(String, String)]): Unit = {
    builder.append(
      s"\\begin{tabularx}{\\linewidth}{@{}>{\\normalfont\\normalsize\\raggedright\\arraybackslash}p{5.5cm}@{\\hspace{0.4em}}X@{}}\n\\$topRule\n"
    )
    rows.iterator.map((key, value) => s"$key & $value").addString(builder, " \\\\\\midrule\n")
    builder.append(s" \\\\\n\\$bottomRule\n\\end{tabularx}\n")
  }

  private def poRow(po: ModulePOProtocol, id: UUID): String = {
    def label(fullPo: String, suffix: String) =
      programsById.get(fullPo) match {
        case Some(program) =>
          val name = escape(strings.label(program, program.specialization))
          Some(s"$name PO-${program.po.version}$suffix")
        case None =>
          logger.error(s"skipping unavailable po relation: module=$id po=$fullPo")
          None
      }

    val mandatory = po.mandatory.filterNot(_.po == currentPO.id).sortBy(_.po).flatMap { p =>
      val semesters =
        if p.recommendedSemester.isEmpty then "" else p.recommendedSemester.sorted.mkString(" (Sem. ", ", ", ")")
      label(p.fullPo, semesters)
    }
    val optional =
      po.optional.filterNot(_.po == currentPO.id).sortBy(_.po).flatMap(p => label(p.fullPo, " (Wahlmodul)"))
    val divider = Option.when(mandatory.nonEmpty && optional.nonEmpty)("\\rule[0.6ex]{.3\\linewidth}{0.1pt}")
    if mandatory.isEmpty && optional.isEmpty then strings.noneLabel
    else (mandatory ++ divider ++ optional).mkString("\\newline ")
  }

  private def prerequisitesRow(entry: Option[ModulePrerequisiteEntryProtocol], id: UUID): String =
    entry.fold(strings.noneLabel) { p =>
      val labels = p.modules.map { prerequisite =>
        moduleLabel(prerequisite).getOrElse {
          logger.error(s"unable to find prerequisite module $prerequisite for module $id")
          ""
        }
      }
      val modules =
        Option.when(labels.nonEmpty)(s"${messages("latex.module_catalog.module.label")}: ${labels.mkString(", ")}")
      (Option.when(p.text.nonEmpty)(escape(p.text)) ++ modules).mkString("\\newline ")
    }

  private def peopleRow(ids: NonEmptyList[String]): String =
    sortedPeople.filter(p => ids.exists(_ == p.id)).map(p => escape(fmtIdentity(p))).mkString("\\newline ")

  private def assessmentMethodsRow(methods: ModuleAssessmentMethodsProtocol): String =
    if methods.mandatory.isEmpty then strings.noneLabel
    else
      methods.mandatory
        .sortBy(_.method)
        .map { a =>
          val method = escape(strings.label(methodsById.get(a.method)))
          a.percentage.fold(method)(d => s"$method (${fmtDouble(d)} \\%)")
        }
        .mkString("\\newline ")

  private def printModule(
      module: ModuleProtocol,
      lastModified: LocalDate,
      context: RenderingContext,
      semesters: List[Int],
      parent: Option[UUID]
  ): Unit = {
    val id = module.id.get
    consumedModules += id
    val m           = module.metadata
    val recommended =
      if semesters.isEmpty then strings.unknownLabel
      else s"${semesters.map(s => s"$s.").mkString(", ")} ${strings.semesterLabel}"

    sectionWithRef(m.title, id, parent.nonEmpty)
    printTable(
      "toprule",
      "midrule",
      List(
        strings.moduleAbbrevLabel        -> escape(m.abbrev),
        strings.moduleTitleLabel         -> escape(m.title),
        strings.moduleTypeLabel          -> currentModuleType(m, parent, context),
        strings.ectsLabel                -> fmtDouble(m.ects),
        strings.languageLabel            -> escape(strings.label(payload.languages.find(_.id == m.language))),
        strings.durationLabel            -> s"${m.duration} ${strings.semesterLabel}",
        strings.recommendedSemesterLabel -> recommended,
        strings.frequencyLabel           -> escape(strings.label(payload.seasons.find(_.id == m.season))),
        strings.moduleCoordinatorLabel   -> peopleRow(m.moduleManagement),
        strings.lecturersLabel           -> peopleRow(m.lecturers)
      )
    )

    def toLatex(markdown: String, fallback: String): String =
      printer.toLatex(markdown, headingShift = if parent.nonEmpty then 2 else 1) match {
        case Left((error, stdErr)) =>
          logger.error(s"Markdown to LaTeX conversion failed for module $id: $stdErr", error)
          fallback
        case Right(text) => rewriteContentHeadings(text)
      }

    val content  = if ModuleLanguage.isEnglish(m.language) then module.enContent else module.deContent
    val markdown = List(
      strings.learningOutcomeModuleCatalogLabel            -> content.learningOutcome,
      strings.moduleContentModuleCatalogLabel              -> content.content,
      strings.teachingAndLearningMethodsModuleCatalogLabel -> content.teachingAndLearningMethods,
      strings.recommendedReadingModuleCatalogLabel         -> content.recommendedReading
    ).collect { case (heading, text) if !text.isBlank => s"## $heading\n$text\n\n" }.mkString
    builder.append(toLatex(markdown, "ERROR\n\n"))

    val particularities =
      if content.particularities.isBlank then strings.noneLabel else toLatex(content.particularities, "ERROR")
    def requirement(text: Option[String])   = text.filter(_.nonEmpty).fold(strings.noneLabel)(escape)
    val (workload, contactHours, selfStudy) = strings.workloadLabels(m.workload, m.ects, currentPO.ectsFactor)
    printTable(
      "midrule",
      "bottomrule",
      List(
        strings.assessmentMethodLabel -> assessmentMethodsRow(m.assessmentMethods),
        workload,
        contactHours,
        selfStudy,
        strings.recommendedPrerequisitesLabel     -> prerequisitesRow(m.prerequisites.recommended, id),
        strings.requiredPrerequisitesLabel        -> prerequisitesRow(m.prerequisites.required, id),
        strings.attendanceRequirementLabel        -> requirement(m.attendanceRequirement.map(_.min)),
        strings.assessmentPrerequisiteLabel       -> requirement(m.assessmentPrerequisite.map(_.modules)),
        strings.poLabelShort                      -> poRow(m.po, id),
        strings.particularitiesModuleCatalogLabel -> particularities,
        strings.lastModifiedLabel                 -> lastModified.format(localDatePattern)
      ) ++ Option.when(isPreview)("ID" -> id.toString)
    )
  }

  private def sectionWithRef(text: String, id: UUID, isChild: Boolean) = {
    val command = if isChild then "subsubsection" else "subsection"
    builder.append(s"\\$command{${escape(text)}}\\label{sec:$id}\n")
  }

}
