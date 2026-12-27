package database

import java.util.UUID

import scala.concurrent.ExecutionContext

import slick.dbio.DBIO

package object repo {

  /** Serializes overlapping batches in module order, including modules that do not yet have a row to lock. */
  private[repo] def lockModuleBatch(namespace: String, modules: Seq[UUID]) = {
    import database.MyPostgresProfile.api.*
    import database.MyPostgresProfile.MyAPI.setUUIDArray
    sql"""select pg_advisory_xact_lock(hashtextextended($namespace || ':' || id::text, 0))
          from unnest(${modules.toList}::uuid[]) as m(id) order by id""".as[String]
  }

  extension [A](self: DBIO[Seq[A]]) {
    def single(using ExecutionContext): DBIO[A] =
      self.flatMap(xs =>
        xs.size match {
          case 1 =>
            DBIO.successful(xs.head)
          case 0 =>
            DBIO.failed(new Exception("expected one element, but found none"))
          case _ =>
            DBIO.failed(new Exception(s"expected one element, but found: $xs"))
        }
      )
  }
}
