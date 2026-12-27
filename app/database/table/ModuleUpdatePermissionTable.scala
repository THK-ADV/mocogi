package database.table

import java.util.UUID

import auth.CampusId
import database.Schema
import models.ModuleUpdatePermissionType
import slick.jdbc.PostgresProfile.api.*

private[database] final class ModuleUpdatePermissionTable(tag: Tag)
    extends Table[(UUID, CampusId, ModuleUpdatePermissionType)](
      tag,
      Some(Schema.Modules.name),
      "module_update_permission"
    ) {

  def module = column[UUID]("module", O.PrimaryKey)

  def campusId = column[CampusId]("campus_id", O.PrimaryKey)

  def kind = column[ModuleUpdatePermissionType]("kind")

  def * = (module, campusId, kind)
}
