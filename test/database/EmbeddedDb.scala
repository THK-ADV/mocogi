package database

import java.nio.file.Files
import java.nio.file.Path
import javax.sql.DataSource

import scala.util.Using

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import play.api.db.evolutions.ThisClassLoaderEvolutionsReader
import play.api.db.evolutions.UpScript

/** Postgres owned by the test JVM, with the schema of evolutions, views and functions and the `reference-data.sql`. */
private object EmbeddedDb {

  // Evolution 9 moves views which only ever existed through views.sql
  private val moveView = """ALTER (MATERIALIZED )?VIEW public\.\w+ SET SCHEMA \w+""".r

  /** Starts the server and returns the JDBC URL of the database, which evolution 10 expects to be named `mocogi`. */
  def start(): String = {
    val server = EmbeddedPostgres.builder().setLocaleConfig("locale", "C").start()
    execute(server.getPostgresDatabase, "CREATE DATABASE mocogi")
    val db = server.getDatabase("postgres", "mocogi")
    evolutions.foreach(execute(db, _))
    List("conf/sql/views.sql", "conf/sql/functions.sql", "test/database/reference-data.sql")
      .foreach(file => execute(db, Files.readString(Path.of(file))))
    server.getJdbcUrl("postgres", "mocogi")
  }

  private def evolutions: Seq[String] =
    ThisClassLoaderEvolutionsReader
      .evolutions("default")
      .flatMap(e => UpScript(e).statements.filterNot(e.revision == 9 && moveView.matches(_)))

  private def execute(db: DataSource, sql: String): Unit =
    Using.resource(db.getConnection)(c => Using.resource(c.createStatement())(_.execute(sql)))
}
