package database

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Using

import com.typesafe.config.Config
import com.typesafe.config.ConfigFactory
import com.zaxxer.hikari.HikariDataSource
import database.MyPostgresProfile.api.*
import org.scalatest.Outcome
import org.scalatest.TestSuite
import play.api.db.slick.DatabaseConfigProvider
import slick.basic.BasicProfile
import slick.basic.DatabaseConfig
import slick.util.AsyncExecutor

/**
 * JDBC pool for the DB suites. Uses an [[EmbeddedDb]] unless `TEST_JDBC_URL` points at a copy of production, which
 * [[RequiresProductionCopy]] suites need, e.g. `jdbc:postgresql://localhost:5432/mocogi_test` as restored by
 * `./scripts/sync-test-db-from-prod.sh`.
 *
 * Env: `TEST_JDBC_URL`, `TEST_DB_USER`, `TEST_DB_PASSWORD`, `TEST_DB_POOL`.
 */
object TestDb {

  val profile: MyPostgresProfile.type = MyPostgresProfile

  private val productionCopyUrl = sys.env.get("TEST_JDBC_URL")
  private val maxPool           = sys.env.getOrElse("TEST_DB_POOL", "4").toInt

  val isProductionCopy: Boolean = productionCopyUrl.isDefined
  lazy val jdbcUrl: String      = productionCopyUrl.getOrElse(EmbeddedDb.start())
  val dbUser: String            = sys.env.getOrElse("TEST_DB_USER", "postgres")
  val dbPass: String            = sys.env.getOrElse("TEST_DB_PASSWORD", "")

  implicit val executionContext: ExecutionContext = ExecutionContext.global

  private val startLock = new Object
  private var started   = false

  lazy val dataSource: HikariDataSource = {
    val ds = new HikariDataSource()
    ds.setJdbcUrl(jdbcUrl)
    ds.setUsername(dbUser)
    ds.setPassword(dbPass)
    ds.setMaximumPoolSize(maxPool)
    ds
  }

  lazy val db: Database = {
    start()
    profile.backend.Database.forDataSource(
      dataSource,
      Some(maxPool),
      AsyncExecutor.default(),
      keepAliveConnection = false
    )
  }

  lazy val hasDraftEvolution20: Boolean = runSync(
    sql"""SELECT NOT EXISTS (
            SELECT FROM information_schema.columns
            WHERE table_schema = 'modules' AND table_name = 'module_draft' AND column_name = 'module_json_validated'
          )""".as[Boolean].head
  )

  /** Provides [[db]] to repositories. */
  lazy val databaseConfigProvider: DatabaseConfigProvider = new DatabaseConfigProvider {
    private val databaseConfig = new DatabaseConfig[MyPostgresProfile.type] {
      override val profile: MyPostgresProfile.type = MyPostgresProfile
      override val db: profile.backend.Database    = TestDb.db
      override val config: Config                  = ConfigFactory.empty()
      override val profileName: String             = MyPostgresProfile.getClass.getName.stripSuffix("$")
      override val profileIsObject: Boolean        = true
    }

    override def get[P <: BasicProfile]: DatabaseConfig[P] = databaseConfig.asInstanceOf[DatabaseConfig[P]]
  }

  /** Verifies connectivity once per JVM. */
  def start(): Unit =
    startLock.synchronized {
      if (!started) {
        Using.resource(dataSource.getConnection)(c =>
          Using.resource(c.createStatement())(_.executeQuery("SELECT 1").next())
        )
        started = true
      }
    }

  def run[R](action: DBIO[R]): Future[R] = db.run(action)

  def runSync[R](action: DBIO[R]): R = {
    import scala.concurrent.duration.*
    import scala.concurrent.Await
    Await.result(db.run(action), 120.seconds)
  }
}

/** Cancels the tests of a suite which relies on production data if there is none. */
trait RequiresProductionCopy extends TestSuite {
  protected override def withFixture(test: NoArgTest): Outcome = {
    assume(TestDb.isProductionCopy, "TEST_JDBC_URL is not set")
    super.withFixture(test)
  }
}
