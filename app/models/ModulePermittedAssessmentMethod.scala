package models

import java.util.UUID

case class ModulePermittedAssessmentMethod(module: UUID, assessmentMethods: List[String])
