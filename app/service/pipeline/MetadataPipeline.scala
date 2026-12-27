package service.pipeline

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import cats.data.EitherT
import cats.syntax.either.*
import cli.MarkdownCLI
import models.*
import ops.toFuture
import ops.unwrap
import parsing.types.Module
import parsing.types.ModuleContent
import parsing.types.ParsedMetadata
import printing.yaml.ModuleYamlPrinter
import printer.PrintingError
import service.ModuleService
import validation.ModuleRelationGraph

@Singleton
final class MetadataPipeline @Inject() (
    private val parser: MetadataParsingService,
    private val moduleService: ModuleService,
    private val moduleYamlPrinter: ModuleYamlPrinter,
    private val markdownCLI: MarkdownCLI,
    implicit val ctx: ExecutionContext
) {
  private type ParsedModule = (ParsedMetadata, ModuleContent, ModuleContent)

  def parseValidate(print: Print): Future[Module] =
    for {
      parsed   <- parser.parse(print).unwrap
      context  <- validationContext()
      metadata <- validate(context, parsed._1).toFuture
    } yield Module(metadata, parsed._2, parsed._3)

  def parseValidateMany(prints: Seq[Print]): Future[Either[Seq[PipelineError], Seq[(Print, Module)]]] = {
    val parse   = parser.parseMany(prints)
    val context = validationContext()
    for {
      parsed  <- parse
      context <- context
    } yield parsed.flatMap(MetadataValidationService.validateMany(context, _))
  }

  /**
   * Parses, lints and validates all prints, collecting all errors. Modules may reference published modules and modules
   * that are newly created on preview but not yet published.
   */
  def fullCheck(prints: Seq[Print]): Future[Either[Seq[PipelineError], Seq[(Print, Module)]]] =
    check(prints, validationContext())

  /**
   * Like [[fullCheck]], but for publishing modules to main: modules may only reference published modules (except the
   * `deleted` ones) or each other, because unpublished modules are unknown to main and its database import.
   */
  def publicationCheck(
      prints: Seq[Print],
      deleted: Set[UUID]
  ): Future[Either[Seq[PipelineError], Seq[(Print, Module)]]] =
    check(
      prints,
      moduleService.allModuleCoreWithRelations().map { (modules, relations) =>
        val published = modules.collect { case m if !deleted.contains(m.id) => m.id -> m }.toMap
        ValidationContext(published, ModuleRelationGraph(relations -- deleted))
      }
    )

  /** Parses, lints and validates all prints against `context`, collecting all errors. */
  private def check(
      prints: Seq[Print],
      context: Future[ValidationContext]
  ): Future[Either[Seq[PipelineError], Seq[(Print, Module)]]] = {
    val parse = parser.parseAll(prints)
    for {
      (parseFailures, parsed) <- parse
      linted                  <- Future {
        val failedInputs = parseFailures.map { (print, error) => error.metadata -> print.value }
        val parsedInputs = parsed.map { (print, metadata, _, _) => Some(metadata.id) -> print.value }
        markdownCLI.lint(failedInputs ++ parsedInputs)
      }
      context <- context
    } yield {
      val lintErrors = linted.fold(
        error => Seq(PipelineError.Printer(PrintingError("Markdown lint", error), None)),
        _.map { (moduleId, error) =>
          PipelineError.Printer(PrintingError("Markdown lint", error), moduleId)
        }
      )
      val validation       = MetadataValidationService.validateMany(context, parsed)
      val validationErrors = validation.swap.getOrElse(Seq.empty)
      val errors           = parseFailures.map(_._2) ++ lintErrors ++ validationErrors

      Either.cond(errors.isEmpty, validation.getOrElse(Seq.empty), errors)
    }
  }

  def printParseValidate(
      protocol: ModuleProtocol,
      moduleId: UUID
  ): Future[Either[PipelineError, (Module, Print)]] =
    (for {
      raw              <- EitherT.fromEither[Future](print(protocol, moduleId))
      formatted        <- EitherT(format(raw, moduleId))
      (parsed, de, en) <- EitherT(parse(formatted, moduleId))
      metadata         <- EitherT(validate(parsed))
    } yield (Module(metadata, de, en), formatted)).value

  private def validationContext(): Future[ValidationContext] = {
    val live    = moduleService.allModuleCoreWithRelations()
    val created = moduleService.allNewlyCreated()

    for {
      (liveModules, relations) <- live
      createdModules           <- created
      modulesById = (liveModules ++ createdModules).map(module => module.id -> module).toMap
    } yield ValidationContext(modulesById, ModuleRelationGraph(relations))
  }

  private def print(
      protocol: ModuleProtocol,
      moduleId: UUID
  ): Either[PipelineError, Print] =
    moduleYamlPrinter
      .print(moduleId, protocol)
      .bimap(PipelineError.Printer(_, Some(moduleId)), Print.apply)

  private def format(print: Print, moduleId: UUID): Future[Either[PipelineError, Print]] =
    Future {
      markdownCLI
        .format(print.value)
        .bimap(
          error => PipelineError.Printer(PrintingError("formatted Markdown", error), Some(moduleId)),
          Print.apply
        )
    }

  private def parse(print: Print, moduleId: UUID): Future[Either[PipelineError, ParsedModule]] =
    parser.parse(print).map(_.leftMap(PipelineError.Parser(_, Some(moduleId))))

  private def validate(metadata: ParsedMetadata): Future[Either[PipelineError, Metadata]] =
    validationContext().map(context => validate(context, metadata))

  private def validate(
      context: ValidationContext,
      metadata: ParsedMetadata
  ): Either[PipelineError, Metadata] =
    MetadataValidationService
      .validate(context, metadata)
      .leftMap(errs => PipelineError.validator(errs, Some(metadata.id)))
}
