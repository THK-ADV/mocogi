package parsing.metadata

import helper.*
import models.core.IDLabel
import org.scalatest.wordspec.AnyWordSpec
import parser.Parser
import parsing.ParserSpecHelper

final class SingleValueParserSpec
    extends AnyWordSpec
    with ParserSpecHelper
    with FakeLanguages
    with FakeModuleTypes
    with FakeLocations
    with FakeSeasons
    with FakeStatus {

  private def check[A <: IDLabel](prefix: String, typed: Parser[A], raw: Parser[String], values: Seq[A]): Unit =
    for value <- values do
      s"parse $prefix${value.id} as both a label and an id" in {
        val input = s"$prefix${value.id}\n"
        assert(typed.parse(input) == (Right(value), ""))
        assert(raw.parse(input) == (Right(value.id), ""))
      }

  "Single-value metadata parsers" should {
    check("language: lang.", ModuleLanguageParser.parser, ModuleLanguageParser.raw, fakeLanguages)
    check("type: type.", ModuleTypeParser.parser, ModuleTypeParser.raw, fakeModuleTypes)
    check("location: location.", ModuleLocationParser.parser, ModuleLocationParser.raw, fakeLocations)
    check("frequency: season.", ModuleSeasonParser.parser, ModuleSeasonParser.raw, fakeSeasons)
    check("status: status.", ModuleStatusParser.parser, ModuleStatusParser.raw, fakeStatus)

    "reject an unknown language" in {
      assertError(
        ModuleLanguageParser.parser,
        "language: lang.ger\n",
        "lang.en or lang.de_en or lang.de",
        Some("lang.ger\n")
      )
    }

    "reject an unknown module type" in {
      assertError(
        ModuleTypeParser.parser,
        "type: type.optional\n",
        "type.module or type.generic_module",
        Some("type.optional\n")
      )
    }

    "reject an unknown location" in {
      assertError(
        ModuleLocationParser.parser,
        "location: location.iwz\n",
        "location.su or location.km or location.gm or location.dz",
        Some("location.iwz\n")
      )
    }

    "reject an unknown season" in {
      assertError(
        ModuleSeasonParser.parser,
        "frequency: season.unknown\n",
        "season.ws_ss or season.ws or season.ss",
        Some("season.unknown\n")
      )
    }

    "reject an unknown status" in {
      assertError(
        ModuleStatusParser.parser,
        "status: status.unknown\n",
        "status.inactive or status.active",
        Some("status.unknown\n")
      )
    }
  }
}
