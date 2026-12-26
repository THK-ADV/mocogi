package database.repo.core

import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext

import database.table.core.SpecializationTable
import models.core.Specialization
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import slick.jdbc.JdbcProfile

@Singleton
final class SpecializationRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider,
    implicit val ctx: ExecutionContext
) extends HasDatabaseConfigProvider[JdbcProfile]
    with TableCrudRepository[Specialization, SpecializationTable] {
  import profile.api._

  protected val tableQuery = TableQuery[SpecializationTable]

  protected override def idOf(t: SpecializationTable) = t.id
}
