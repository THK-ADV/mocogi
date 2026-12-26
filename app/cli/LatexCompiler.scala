package cli

import java.nio.file.Path

import scala.sys.process.Process
import scala.sys.process.ProcessLogger
import scala.util.control.NonFatal

object LatexCompiler {

  /**
   * Compiles `file` and returns the path of the PDF, which is created next to it, or the output of the compiler if it
   * fails. Without `nonstopmode`, LaTeX waits for input forever if it cannot find a file.
   */
  def compile(file: Path): Either[String, Path] = {
    val output  = new StringBuilder()
    val name    = file.getFileName.toString
    val process = Process(
      s"latexmk -xelatex -interaction=nonstopmode -no-shell-escape -halt-on-error $name",
      file.getParent.toAbsolutePath.toFile
    )
    try
      if process.!(ProcessLogger(line => output.append(s"$line\n"))) == 0
      then Right(file.resolveSibling(name.replace(".tex", ".pdf")))
      else Left(output.toString)
    catch { case NonFatal(e) => Left(e.getMessage) }
  }
}
