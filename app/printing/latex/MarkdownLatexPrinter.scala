package printing.latex

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

import scala.sys.process.*
import scala.util.control.NonFatal

final class MarkdownLatexPrinter(texCmd: String) {

  /**
   * Converts Markdown to LaTeX. Pandoc passes math and raw blocks through unchanged, so the input must not be able to
   * form LaTeX commands: backslashes are replaced before the conversion, and `^^`, which can encode a backslash (`^^5c`),
   * is split after it.
   */
  def toLatex(input: String, headingShift: Int = 0): Either[(Throwable, String), String] = {
    val inputStream = new ByteArrayInputStream(
      input.replace("\\", "\\textbackslash{}").getBytes(StandardCharsets.UTF_8)
    )
    val command = if headingShift == 0 then texCmd else s"$texCmd --shift-heading-level-by=$headingShift"
    val process = command #< inputStream
    val stdErr  = new StringBuilder()
    val logger  = ProcessLogger(_ => {}, stdErr.append)
    try {
      Right((process !! logger).replaceAll("""\^(?=\^)""", "^{}"))
    } catch {
      case NonFatal(e) =>
        Left(e, stdErr.toString())
    }
  }
}
