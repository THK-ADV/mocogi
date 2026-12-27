package printing.latex

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

import scala.sys.process.*
import scala.util.control.NonFatal
import scala.util.Try

import ops.FileOps.deleteDirectory

final class WordLatexPrinter(cmd: String, outputFolder: String) {

  /**
   * Converts the Word file to the introduction of the PO. The files are prepared in a temporary folder next to the
   * target, so that a previous introduction is only replaced after the whole conversion has succeeded. If replacing
   * fails, the previous introduction is moved back or, if that is not possible, kept in the temporary folder.
   */
  def toLatex(wordPath: Path, po: String): Try[Path] =
    Try {
      val root   = Paths.get(outputFolder).toAbsolutePath.normalize()
      val target = root.resolve(po).normalize()
      require(target.getParent == root, s"invalid po: $po")

      val tmp = Files.createTempDirectory(root, "intro-")
      val old = tmp.resolve("old")
      try {
        val dir             = Files.createDirectory(tmp.resolve("new"))
        val dest            = dir.resolve(s"$po.tex")
        val (exitCode, out) = execCmd(dir, wordPath, dest)
        if exitCode != 0 then throw new Exception(s"failed to covert word to latex: ${out.toString()}")
        val texFile = TextIntroRewriter().rewrite(dest).get
        if Files.exists(target) then Files.move(target, old)
        try Files.move(dir, target)
        catch {
          case NonFatal(e) =>
            if Files.exists(old) then Try(Files.move(old, target)).failed.foreach(e.addSuppressed)
            throw e
        }
        if Files.exists(old) then old.deleteDirectory()
        target.resolve(texFile.getFileName)
      } finally if !Files.exists(old) then tmp.deleteDirectory()
    }

  private def execCmd(ctx: Path, src: Path, dest: Path): (Int, StringBuilder) = {
    val process = dest.toFile #< Process(cmd, ctx.toFile) #< src.toFile
    val out     = new StringBuilder()
    val pLogger = ProcessLogger(s => out.append(s))
    (process ! pLogger, out)
  }
}
