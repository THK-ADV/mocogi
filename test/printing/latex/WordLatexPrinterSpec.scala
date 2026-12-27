package printing.latex

import java.nio.file.Files
import java.nio.file.Path

import scala.jdk.CollectionConverters.*
import scala.util.Using

import ops.FileOps.deleteDirectory
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

final class WordLatexPrinterSpec extends AnyWordSpec with Matchers {

  /** Runs the command on an intro folder which already holds an introduction of `inf_mi5`. */
  private def withIntro(test: (Path, Path, String => WordLatexPrinter) => Unit): Unit = {
    val root = Files.createTempDirectory("word-latex-printer")
    try {
      val intros = Files.createDirectory(root.resolve("intros"))
      val word   = Files.writeString(root.resolve("upload"), "new")
      Files.createDirectories(intros.resolve("inf_mi5/media"))
      Files.writeString(intros.resolve("inf_mi5/intro_inf_mi5.tex"), "old")
      Files.writeString(intros.resolve("inf_mi5/media/old.png"), "old")
      test(intros, word, WordLatexPrinter(_, intros.toString))
    } finally root.deleteDirectory()
  }

  private def files(dir: Path): Map[String, String] =
    Using.resource(Files.walk(dir)) {
      _.iterator().asScala
        .filter(Files.isRegularFile(_))
        .map(p => dir.relativize(p).toString -> Files.readString(p))
        .toMap
    }

  "WordLatexPrinter" should {
    "replace the previous introduction, including its media" in withIntro { (intros, word, printer) =>
      printer("tee new.png").toLatex(word, "inf_mi5").get

      files(intros) shouldBe Map("inf_mi5/intro_inf_mi5.tex" -> "new", "inf_mi5/new.png" -> "new")
      Using.resource(Files.list(intros))(_.count()) shouldBe 1
    }

    Seq(
      "the command fails"               -> "false",
      "the command is missing"          -> "no-such-command",
      "the output can not be rewritten" -> "printf \\377"
    ).foreach { (reason, cmd) =>
      s"keep the previous introduction if $reason" in withIntro { (intros, word, printer) =>
        val previous = files(intros)

        printer(cmd).toLatex(word, "inf_mi5").isFailure shouldBe true
        files(intros) shouldBe previous
        Using.resource(Files.list(intros))(_.count()) shouldBe 1
      }
    }

    "reject POs outside of the intro folder" in withIntro { (intros, word, printer) =>
      val root     = intros.getParent
      val previous = files(root)

      Seq("..", "../other", root.resolve("other").toString, ".", "", "inf_mi5/media").foreach { po =>
        withClue(po)(printer("cat").toLatex(word, po).isFailure shouldBe true)
      }
      files(root) shouldBe previous
      Files.exists(root.resolve("other")) shouldBe false
    }
  }
}
