package controllers

import java.util.UUID

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import parser.ParsingError
import play.api.libs.json.Json
import printer.PrintingError
import service.pipeline.PipelineError
import validation.ValidationError

final class PipelineErrorFormatSpec extends AnyWordSpec with Matchers {

  "PipelineError.writes" should {
    val metadata = UUID.randomUUID()
    val mismatch = Json.obj("expected" -> "exp", "found" -> "fo")

    for (tag, error, details) <- List(
        ("parsing-error", PipelineError.Parser(ParsingError("exp", "fo"), Some(metadata)), mismatch),
        ("printing-error", PipelineError.Printer(PrintingError("exp", "fo"), Some(metadata)), mismatch),
        (
          "validation-error",
          PipelineError.Validator(ValidationError(List("abc", "def")), Some(metadata)),
          Json.obj("errs" -> Json.arr("abc", "def"))
        )
      )
    do
      s"serialize $tag" in {
        PipelineError.writes.writes(error) shouldBe
          Json.obj("tag" -> tag, "metadata" -> metadata.toString, "error" -> details)
      }
  }
}
