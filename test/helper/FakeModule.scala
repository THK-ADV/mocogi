package helper

import java.util.UUID

import cats.data.NonEmptyList
import models.*
import models.core.ExamPhases.ExamPhase
import parsing.types.ModuleContent

object FakeModule {
  private def emptyContent: ModuleContent = ModuleContent("", "", "", "", "")

  def protocol(
      id: UUID,
      title: String,
      moduleType: String = "module",
      mandatory: List[ModulePOMandatoryProtocol] = Nil,
      optional: List[ModulePOOptionalProtocol] = Nil
  ): ModuleProtocol =
    ModuleProtocol(
      Some(id),
      MetadataProtocol(
        title,
        title.take(3).toUpperCase,
        moduleType,
        5.0,
        "de",
        1,
        "ws",
        ModuleWorkload(0, 0, 0, 0, 0, 0),
        "active",
        "gm",
        None,
        None,
        NonEmptyList.one("nn"),
        NonEmptyList.one("nn"),
        ModuleAssessmentMethodsProtocol(List(ModuleAssessmentMethodEntryProtocol("exam", None, Nil))),
        Examiner.NN,
        NonEmptyList.one(ExamPhase.none.id),
        ModulePrerequisitesProtocol(None, None),
        ModulePOProtocol(mandatory, optional),
        None,
        None
      ),
      emptyContent,
      emptyContent
    )
}
