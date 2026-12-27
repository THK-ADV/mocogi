package parsing.metadata

import cats.syntax.all.*
import models.core.PO
import models.core.Specialization
import models.ModulePOMandatoryProtocol
import models.ModulePOOptionalProtocol
import models.ModulePOProtocol
import parser.Parser
import parser.Parser.*
import parser.ParserOps.*
import parser.ParsingError
import parsing.intForKey
import parsing.multipleValueParser
import parsing.types.ModulePOMandatory
import parsing.types.ParsedPOOptional
import parsing.types.ParsedPOs
import parsing.uuidParser

object ModulePOParser {

  def studyProgramKey                = "study_program"
  def studyProgramPrefix             = "study_program."
  def modulePOMandatoryKey           = "po_mandatory:"
  def modulePOElectiveKey            = "po_optional:"
  def instanceOfKey                  = "instance_of"
  def modulePrefix                   = "module."
  def partOfCatalogKey               = "part_of_catalog"
  def recommendedSemesterKey         = "recommended_semester"
  def recommendedSemesterPartTimeKey = "recommended_semester_part_time"

  private[parsing] def studyProgramParser(
      using pos: Seq[PO],
      specializations: Seq[Specialization]
  ): Parser[(PO, Option[Specialization])] = {
    def resolve[A](id: String, options: Seq[A])(key: A => String): Either[ParsingError, A] =
      options.find(key(_) == id).toRight(ParsingError(options.map(key).sorted.reverse.mkString(" or "), id))

    studyProgramParserRaw.flatMap { (poId, specializationId) =>
      Parser { rest =>
        val result = for {
          po             <- resolve(poId, pos)(_.id)
          specialization <- specializationId.traverse(id => resolve(id, specializations)(_.id))
        } yield (po, specialization)
        result -> rest
      }
    }
  }

  private[parsing] def studyProgramParserRaw: Parser[(String, Option[String])] =
    prefix(s"- $studyProgramKey:")
      .skip(zeroOrMoreSpaces)
      .skip(prefix(studyProgramPrefix))
      .take(prefixTo("\n").or(rest))
      .flatMap { value =>
        value.trim.split("\\.", -1) match {
          case Array(po) if po.nonEmpty                        => always((po, None))
          case Array(po, spec) if po.nonEmpty && spec.nonEmpty => always((po, Some(spec)))
          case _                                               => never("po and one specialization at most")
        }
      }

  private def recommendedSemesterParser =
    multipleValueParser(recommendedSemesterKey, int).option.map(
      _.getOrElse(Nil)
    )

  private def recommendedSemesterPartTimeParser = intForKey(recommendedSemesterPartTimeKey).option

  private def instanceOfParser =
    prefix(s"$instanceOfKey:")
      .skip(zeroOrMoreSpaces)
      .take(prefix(modulePrefix).take(prefixTo("\n").or(rest)))
      .flatMap(uuidParser)

  private def partOfCatalogParser =
    prefix(s"${partOfCatalogKey}:")
      .skip(zeroOrMoreSpaces)
      .take(boolean)

  private[parsing] def mandatoryParser(
      implicit pos: Seq[PO],
      specializations: Seq[Specialization]
  ): Parser[List[ModulePOMandatory]] =
    prefix(modulePOMandatoryKey)
      .skip(zeroOrMoreSpaces)
      .take(
        studyProgramParser
          .skip(zeroOrMoreSpaces)
          .zip(recommendedSemesterParser)
          .skip(zeroOrMoreSpaces)
          .take(recommendedSemesterPartTimeParser)
          .many(zeroOrMoreSpaces)
          .map(_.map {
            case ((po, spec), recSem, recSemPartTime) =>
              ModulePOMandatory(po, spec, recSem, recSemPartTime)
          })
      )

  private[parsing] def electiveParser(
      implicit pos: Seq[PO],
      specializations: Seq[Specialization]
  ): Parser[List[ParsedPOOptional]] =
    prefix(modulePOElectiveKey)
      .skip(zeroOrMoreSpaces)
      .take(
        studyProgramParser
          .skip(zeroOrMoreSpaces)
          .zip(instanceOfParser)
          .skip(zeroOrMoreSpaces)
          .take(partOfCatalogParser)
          .skip(zeroOrMoreSpaces)
          .take(recommendedSemesterParser)
          .many(zeroOrMoreSpaces)
          .map(_.map {
            case ((po, spec), io, cat, recSem) =>
              ParsedPOOptional(po, spec, io, cat, recSem)
          })
      )

  private[parsing] def parser(implicit pos: Seq[PO], specializations: Seq[Specialization]) =
    mandatoryParser.option
      .map(_.getOrElse(Nil))
      .zip(electiveParser.option.map(_.getOrElse(Nil)))
      .map(ParsedPOs.apply)

  private[parsing] def mandatoryParserRaw: Parser[List[ModulePOMandatoryProtocol]] =
    prefix(modulePOMandatoryKey)
      .skip(zeroOrMoreSpaces)
      .take(
        studyProgramParserRaw
          .skip(zeroOrMoreSpaces)
          .zip(recommendedSemesterParser)
          .skip(zeroOrMoreSpaces)
          .take(recommendedSemesterPartTimeParser)
          .many(zeroOrMoreSpaces)
          .map(_.map {
            case ((po, spec), recSem, recSemPartTime) =>
              ModulePOMandatoryProtocol(po, spec, recSem, recSemPartTime)
          })
      )

  private[parsing] def electiveParserRaw: Parser[List[ModulePOOptionalProtocol]] =
    prefix(modulePOElectiveKey)
      .skip(zeroOrMoreSpaces)
      .take(
        studyProgramParserRaw
          .skip(zeroOrMoreSpaces)
          .zip(instanceOfParser)
          .skip(zeroOrMoreSpaces)
          .take(partOfCatalogParser)
          .skip(zeroOrMoreSpaces)
          .take(recommendedSemesterParser)
          .many(zeroOrMoreSpaces)
          .map(_.map {
            case ((po, spec), io, cat, recSem) =>
              ModulePOOptionalProtocol(po, spec, io, cat, recSem)
          })
      )

  private[parsing] def raw =
    mandatoryParserRaw.option
      .map(_.getOrElse(Nil))
      .zip(electiveParserRaw.option.map(_.getOrElse(Nil)))
      .map(ModulePOProtocol.apply.tupled)
}
