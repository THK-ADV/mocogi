package parsing.metadata

import java.util.UUID

import models.ModulePrerequisiteEntryProtocol
import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.EitherValues
import parsing.metadata.ModulePrerequisitesParser.recommendedPrerequisitesParser
import parsing.metadata.ModulePrerequisitesParser.recommendedPrerequisitesParserRaw
import parsing.types.ParsedPrerequisiteEntry
import parsing.types.ParsedPrerequisites

class ModulePrerequisitesParserSpec extends AnyWordSpec with EitherValues {

  "A Module Prerequisites Parser" should {
    "parse prerequisites" in {
      val m1    = UUID.randomUUID
      val m2    = UUID.randomUUID
      val input =
        s"""recommended_prerequisites:
           |  text: benötigt werden kenntnisse in algebra und java und ein pc.
           |  modules:
           |    - module.$m1
           |    - module.$m2""".stripMargin
      val (res, rest) = recommendedPrerequisitesParser.parse(input)
      assert(
        res.value == ParsedPrerequisiteEntry(
          "benötigt werden kenntnisse in algebra und java und ein pc.",
          List(m1, m2)
        )
      )
      assert(rest.isEmpty)

      val (rawResult, rawRest) = recommendedPrerequisitesParserRaw.parse(input)
      assert(
        rawResult.value == ModulePrerequisiteEntryProtocol(
          "benötigt werden kenntnisse in algebra und java und ein pc.",
          List(m1, m2)
        )
      )
      assert(rawRest.isEmpty)
    }

    "parse multiline prerequisite text without swallowing sibling keys" in {
      val m1    = UUID.randomUUID
      val m2    = UUID.randomUUID
      val input =
        s"""recommended_prerequisites:
           |  text: |
           |    benötigt werden grundlagen in algebra.
           |
           |    ein sicherer umgang mit java hilft ebenfalls.
           |  modules:
           |    - module.$m1
           |    - module.$m2
           |status: status.inactive""".stripMargin
      val (res, rest) = ModulePrerequisitesParser.parser.parse(input)
      assert(
        res.value.recommended.contains(
          ParsedPrerequisiteEntry(
            "benötigt werden grundlagen in algebra.\n\nein sicherer umgang mit java hilft ebenfalls.\n",
            List(m1, m2)
          )
        )
      )
      assert(res.value.required.isEmpty)
      assert(rest == "status: status.inactive")
    }

    "parse prerequisites without text" in {
      val m1    = UUID.randomUUID
      val m2    = UUID.randomUUID
      val input =
        s"""recommended_prerequisites:
           |  modules:
           |    - module.$m1
           |    - module.$m2""".stripMargin
      val (res, rest) = recommendedPrerequisitesParser.parse(input)
      assert(
        res.value == ParsedPrerequisiteEntry(
          "",
          List(m1, m2),
        )
      )
      assert(rest.isEmpty)

      val (rawResult, rawRest) = recommendedPrerequisitesParserRaw.parse(input)
      assert(
        rawResult.value == ModulePrerequisiteEntryProtocol(
          "",
          List(m1, m2),
        )
      )
      assert(rawRest.isEmpty)
    }

    "parse module references without list markers" in {
      val input = """recommended_prerequisites:
                    |  text: dadasssdasd
                    |  modules: module.5941afae-a356-4dce-9e9b-1b70371c8202
                    |required_prerequisites:
                    |  text: test
                    |  modules: module.438d1da2-cf41-4978-a9d3-e53f74f1e2ad
                    |status: status.inactive""".stripMargin
      val (res, rest) = ModulePrerequisitesParser.parser.parse(input)
      assert(
        res.value == ParsedPrerequisites(
          Some(ParsedPrerequisiteEntry("dadasssdasd", List(UUID.fromString("5941afae-a356-4dce-9e9b-1b70371c8202")))),
          Some(ParsedPrerequisiteEntry("test", List(UUID.fromString("438d1da2-cf41-4978-a9d3-e53f74f1e2ad"))))
        )
      )
      assert(rest == "status: status.inactive")
    }
  }
}
