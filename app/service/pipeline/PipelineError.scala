package service.pipeline

import java.util.UUID

import parser.ParsingError
import play.api.libs.json.Json
import play.api.libs.json.Writes
import printer.PrintingError
import validation.ValidationError

sealed trait PipelineError extends Throwable {
  def error: Throwable
  def metadata: Option[UUID]

  override def getMessage = s"id: $metadata\nmessage:${error.getMessage}"
}

object PipelineError {
  case class Parser(error: ParsingError, metadata: Option[UUID])       extends PipelineError
  case class Printer(error: PrintingError, metadata: Option[UUID])     extends PipelineError
  case class Validator(error: ValidationError, metadata: Option[UUID]) extends PipelineError

  def validator(errs: Seq[String], metadata: Option[UUID]): PipelineError =
    Validator(ValidationError(errs.toList), metadata)

  private given Writes[ParsingError] = Json.writes

  private given Writes[PrintingError] = Json.writes

  private given Writes[ValidationError] = Json.writes

  implicit val writes: Writes[PipelineError] = e =>
    val (tag, error) = e match {
      case Parser(e, _)    => "parsing-error"    -> Json.toJson(e)
      case Printer(e, _)   => "printing-error"   -> Json.toJson(e)
      case Validator(e, _) => "validation-error" -> Json.toJson(e)
    }
    Json.obj("tag" -> tag, "metadata" -> e.metadata, "error" -> error)
}
