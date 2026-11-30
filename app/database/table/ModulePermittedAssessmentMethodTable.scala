package database.table

import java.util.UUID

import database.MyPostgresProfile.api.*
import database.Schema
import models.ModulePermittedAssessmentMethod
import slick.lifted.ProvenShape

private[database] final class ModulePermittedAssessmentMethodTable(tag: Tag)
    extends Table[ModulePermittedAssessmentMethod](
      tag,
      Some(Schema.Modules.name),
      "permitted_assessment_method_for_module"
    ) {

  import database.MyPostgresProfile.MyAPI.simpleArrayColumnExtensionMethods
  import database.MyPostgresProfile.MyAPI.simpleStrListTypeMapper

  def module            = column[UUID]("module", O.PrimaryKey)
  def assessmentMethods = column[List[String]]("assessment_methods")

  /** `id = ANY(assessment_methods)` */
  def permits(id: Rep[String]) = id === assessmentMethods.any

  override def * : ProvenShape[ModulePermittedAssessmentMethod] =
    (module, assessmentMethods) <> (
      ModulePermittedAssessmentMethod.apply,
      ModulePermittedAssessmentMethod.unapply
    )
}
