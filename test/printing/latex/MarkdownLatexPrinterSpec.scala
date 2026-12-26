package printing.latex

import org.scalatest.wordspec.AnyWordSpec

final class MarkdownLatexPrinterSpec extends AnyWordSpec {
  "toLatex" should {
    "keep the input from forming LaTeX commands" in {
      // `cat` returns its input unchanged, as Pandoc does with math and raw blocks
      assert(
        new MarkdownLatexPrinter("cat").toLatex("""\input{a} ^^5cinput{b} ^^^5cinput{c}""") ==
          Right("""\textbackslash{}input{a} ^{}^5cinput{b} ^{}^{}^5cinput{c}""" + System.lineSeparator)
      )
    }
  }
}
