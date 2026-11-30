package parsing.metadata

import cats.data.NonEmptyList
import models.core.ExamPhases.ExamPhase
import parser.Parser
import parsing.multipleValueParser
import parsing.multipleValueRawParser
import parsing.nel

object ExamPhaseParser {
  def key    = "exam_phases"
  def prefix = "exam_phase."

  private[parsing] def parser(using phases: Seq[ExamPhase]): Parser[NonEmptyList[ExamPhase]] =
    multipleValueParser(key, (p: ExamPhase) => s"$prefix${p.id}")(using phases.sortBy(_.id).reverse).option
      .map(_.getOrElse(List(ExamPhase.none)))
      .nel()

  private[parsing] def raw: Parser[NonEmptyList[String]] =
    multipleValueRawParser(key, prefix).option
      .map(_.getOrElse(List(ExamPhase.none.id)))
      .nel()
}
