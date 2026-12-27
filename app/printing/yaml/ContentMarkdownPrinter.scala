package printing.yaml

import parsing.content.ModuleContentHeadings.*
import parsing.types.ModuleContent
import printer.Printer
import printer.Printer.newline
import printer.Printer.prefix

private[printing] object ContentMarkdownPrinter {
  private def content(language: String, heading: String, text: String) = {
    val header = prefix(s"## ($language) $heading:").skip(newline)
    if text.isEmpty then header else header.skip(newline).skip(prefix(text)).skip(newline)
  }

  private def section(heading: Heading, de: String, en: String) =
    content("de", heading.de, de).skip(newline).skip(content("en", heading.en, en))

  val printer: Printer[(ModuleContent, ModuleContent)] =
    Printer {
      case ((de, en), input) =>
        section(learningOutcome, de.learningOutcome, en.learningOutcome)
          .skip(newline)
          .skip(section(moduleContent, de.content, en.content))
          .skip(newline)
          .skip(section(teachingMethods, de.teachingAndLearningMethods, en.teachingAndLearningMethods))
          .skip(newline)
          .skip(section(recommendedReading, de.recommendedReading, en.recommendedReading))
          .skip(newline)
          .skip(section(particularities, de.particularities, en.particularities))
          .print((), input)
    }
}
