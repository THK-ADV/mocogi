package database.repo.core

import javax.inject.Inject
import javax.inject.Singleton

import database.table.core.RoomTable
import models.core.Room
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import slick.jdbc.JdbcProfile

@Singleton
final class RoomRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider
) extends HasDatabaseConfigProvider[JdbcProfile]
    with TableCrudRepository[Room, RoomTable] {
  import profile.api.*

  protected val tableQuery = TableQuery[RoomTable]

  protected override def idOf(t: RoomTable) = t.id.asColumnOf[String]

  override def list() = list(examCapacityOnly = false)

  def list(examCapacityOnly: Boolean) =
    db.run(
      tableQuery
        .filterIf(examCapacityOnly)(r => r.examCapacityOpt.isDefined || r.examCapacityMax.isDefined)
        .sortBy(r => (r.abbrev, r.id))
        .result
    )
}
