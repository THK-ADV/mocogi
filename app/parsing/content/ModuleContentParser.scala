package parsing.content

import parser.Parser
import parser.Parser.*
import parser.ParserOps.*
import parsing.types.ModuleContent

/** Note(MD4C7A): These headings must match mocogi-rules.mjs. */
object ModuleContentHeadings {
  case class Heading(de: String, en: String)

  val learningOutcome    = Heading("Angestrebte Lernergebnisse", "Learning Outcome")
  val moduleContent      = Heading("Modulinhalte", "Module Content")
  val teachingMethods    = Heading("Lehr- und Lernmethoden (Medienformen)", "Teaching and Learning Methods")
  val recommendedReading = Heading("Empfohlene Literatur", "Recommended Reading")
  val particularities    = Heading("Besonderheiten", "Particularities")
}

object ModuleContentParser {
  import ModuleContentHeadings.*

  private def section(heading: Heading, last: Boolean = false): Parser[(String, String)] =
    zeroOrMoreSpaces
      .skip(prefix(heading.de))
      .skip(prefix(":"))
      .skip(newline)
      .take(prefixTo("## (en)"))
      .skip(zeroOrMoreSpaces)
      .skip(prefix(heading.en))
      .skip(prefix(":"))
      .skip(if last then optional(newline) else newline)
      .zip(if last then rest else prefixTo("## (de)"))

  val parser: Parser[(ModuleContent, ModuleContent)] =
    zeroOrMoreSpaces
      .skip(prefix("## (de)"))
      .take(section(learningOutcome))
      .zip(section(moduleContent))
      .take(section(teachingMethods))
      .take(section(recommendedReading))
      .take(section(particularities, last = true))
      .map {
        case ((de1, en1), (de2, en2), (de3, en3), (de4, en4), (de5, en5)) =>
          (
            ModuleContent(de1, de2, de3, de4, de5).normalized(),
            ModuleContent(en1, en2, en3, en4, en5).normalized()
          )
      }
}
