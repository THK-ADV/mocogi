package database

import com.github.tminglei.slickpg.*

trait MyPostgresProfile extends ExPostgresProfile, PgArraySupport, PgPlayJsonSupport, PgDate2Support {
  def pgjson = "jsonb" // jsonb support is in postgres 9.4.0 onward; for 9.3.x use "json"

  // Add back `capabilities.insertOrUpdate` to enable native `upsert` support; for postgres 9.5+
  protected override def computeCapabilities: Set[slick.basic.Capability] =
    super.computeCapabilities + slick.jdbc.JdbcCapabilities.insertOrUpdate

  override val api = MyAPI

  object MyAPI
      extends ExtPostgresAPI
      with ArrayImplicits
      with SimpleArrayPlainImplicits
      with JsonImplicits
      with PlayJsonPlainImplicits
      with Date2DateTimePlainImplicits
}

object MyPostgresProfile extends MyPostgresProfile
