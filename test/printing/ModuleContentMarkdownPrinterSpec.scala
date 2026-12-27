package printing

import org.scalatest.wordspec.AnyWordSpec
import parsing.types.ModuleContent
import printing.yaml.ContentMarkdownPrinter

final class ModuleContentMarkdownPrinterSpec extends AnyWordSpec with PrinterSpec {

  "A Content Printer" should {
    "print" in {
      val de = ModuleContent(
        "Programmieren lernen",
        "- Klassen\n- Vererbung\n- Polymorphie",
        "Slides, Whiteboard",
        "Programmieren lernen mit Kotlin. Kohls, Dobrynin, Leonhardt",
        "nichts"
      )
      val en = ModuleContent(
        "Learn to code",
        "- Classes\n- Inheritance\n- Polymorphism",
        "",
        "Programmieren lernen mit Kotlin. Kohls, Dobrynin, Leonhardt",
        "nothing"
      )
      val res =
        s"""## (de) Angestrebte Lernergebnisse:
           |
           |Programmieren lernen
           |
           |## (en) Learning Outcome:
           |
           |Learn to code
           |
           |## (de) Modulinhalte:
           |
           |- Klassen
           |- Vererbung
           |- Polymorphie
           |
           |## (en) Module Content:
           |
           |- Classes
           |- Inheritance
           |- Polymorphism
           |
           |## (de) Lehr- und Lernmethoden (Medienformen):
           |
           |Slides, Whiteboard
           |
           |## (en) Teaching and Learning Methods:
           |
           |## (de) Empfohlene Literatur:
           |
           |Programmieren lernen mit Kotlin. Kohls, Dobrynin, Leonhardt
           |
           |## (en) Recommended Reading:
           |
           |Programmieren lernen mit Kotlin. Kohls, Dobrynin, Leonhardt
           |
           |## (de) Besonderheiten:
           |
           |nichts
           |
           |## (en) Particularities:
           |
           |nothing\n""".stripMargin
      assert(
        ContentMarkdownPrinter.printer
          .print((de, en), new StringBuilder())
          .value
          .toString() == res
      )
    }
  }
}
