package database.repo

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import auth.CampusId
import database.table.core.IdentityTable
import database.table.ModuleDraftTable
import database.table.ModuleUpdatePermissionTable
import models.*
import models.core.Identity
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import slick.jdbc.JdbcProfile
import slick.jdbc.RowsPerStatement

@Singleton
final class ModuleUpdatePermissionRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider,
    implicit val ctx: ExecutionContext
) extends HasDatabaseConfigProvider[JdbcProfile] {

  import database.table.campusIdColumnType
  import database.table.moduleUpdatePermissionTypeColumnType
  import profile.api.*

  private val tableQuery = TableQuery[ModuleUpdatePermissionTable]

  /**
   * Replaces one kind of permission per module. A campus ID in the new set switches to the requested kind
   * because the primary key is (module, campus ID).
   */
  def replace(modules: Seq[(UUID, Seq[CampusId])], kind: ModuleUpdatePermissionType): Future[Unit] = {
    val ids    = modules.map(_._1)
    val rows   = modules.flatMap((module, people) => people.distinct.map((module, _, kind)))
    val action = DBIO.seq(
      lockModuleBatch("module-permission", ids),
      tableQuery.filter(p => p.module.inSetBind(ids) && p.kind === kind).delete,
      tableQuery.insertOrUpdateAll(rows, RowsPerStatement.One)
    )
    db.run(action.transactionally)
  }

  def allPeopleWithPermissionForModule(module: UUID): Future[Seq[(Identity.Person, ModuleUpdatePermissionType)]] =
    db.run(
      tableQuery
        .filter(_.module === module)
        .join(TableQuery[IdentityTable].filter(_.isPerson))
        .on(_.campusId.asColumnOf[String] === _.campusId)
        .map(a => (a._2, a._1.kind))
        .result
        .map(_.map { case (id, perm) => (Identity.toPersonUnsafe(id), perm) })
    )

  def allGrantedFromModule(module: UUID) = {
    val query =
      sql"select modules.get_users_with_granted_permissions_from_module(${module.toString}::uuid)".as[String].head
    db.run(query)
  }

  def hasPermission(campusId: CampusId, module: UUID): Future[Boolean] =
    db.run(
      tableQuery
        .filter(a => a.module === module && a.campusId === campusId)
        .exists
        .result
    )

  def isAuthorOf(moduleId: UUID, personId: String) =
    db.run(
      TableQuery[ModuleDraftTable]
        .filter(a => a.module === moduleId && a.author === personId)
        .exists
        .result
    )

  def allForUser(cid: CampusId): Future[String] = {
    val query = sql"select modules.get_modules_for_user(${cid.value}::text)".as[String].head
    db.run(query)
  }

  def allForPos(pos: Set[String]): Future[String] = {
    import database.MyPostgresProfile.MyAPI.setStringArray
    val query = sql"select modules.get_modules_for_po(${pos.toList})".as[String].head
    db.run(query)
  }

  // Checks if the module has a PO relationship with any of the passed POs. Both live and draft modules are considered
  def isModulePartOfPO(module: UUID, pos: Set[String]): Future[Boolean] = {
    import database.MyPostgresProfile.MyAPI.setStringArray
    val query = sql"select modules.module_of_po(${module.toString}::uuid, ${pos.toList})".as[Boolean].head
    db.run(query)
  }
}
