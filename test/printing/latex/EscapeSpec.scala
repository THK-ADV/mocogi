package printing.latex

import org.scalatest.wordspec.AnyWordSpec

final class EscapeSpec extends AnyWordSpec {
  "escape" should {
    "print every special character literally" in {
      assert(
        escape("""C# & C_x {50%} $5 ~ ^ \input{/etc/passwd} "q" """) ==
          """C\# \& C\_x \{50\%\} \$5 \textasciitilde{} \textasciicircum{} \textbackslash{}input\{/etc/passwd\} \textquotedbl{}q\textquotedbl{} """
      )
    }
  }
}
