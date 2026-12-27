package controllers

import scala.concurrent.Future

import auth.Authorization
import auth.CampusId
import auth.Token
import cli.GitCLI
import cli.MarkdownCLI
import database.repo.PermissionRepository
import helper.FakeIdentities
import org.mockito.Mockito.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterEach
import org.scalatestplus.mockito.MockitoSugar
import org.scalatestplus.play.guice.GuiceOneAppPerSuite
import permission.PermissionType
import permission.Permissions
import play.api.inject.bind
import play.api.inject.guice.GuiceApplicationBuilder
import play.api.inject.guice.GuiceableModule
import play.api.libs.mailer.MailerClient
import play.api.libs.ws.WSClient
import play.api.Environment
import play.api.Mode
import security.ClientErrorResponse

abstract class AuthenticatedControllerSpec(tokenRoles: Set[String])
    extends AnyFunSuite
    with Matchers
    with MockitoSugar
    with GuiceOneAppPerSuite
    with FakeIdentities
    with BeforeAndAfterEach {
  protected val permissions = mock[PermissionRepository]
  protected val person      = ald
  protected val admin       = Permissions(Map(PermissionType.Admin -> Set.empty))
  private val token         = Token.UserToken(person.firstname, person.lastname, "ald", "ald@example.com", tokenRoles)
  private val authorization = mock[Authorization]
  private val http          = mock[WSClient]
  private val mailer        = mock[MailerClient]
  private val gitCli        = mock[GitCLI]
  private val markdown      = mock[MarkdownCLI]

  protected def bindings: Seq[GuiceableModule]

  override def fakeApplication() =
    new GuiceApplicationBuilder()
      .configure(
        "slick.dbs.default.db.url"             -> "jdbc:disabled:tests",
        "slick.dbs.default.db.user"            -> "",
        "slick.dbs.default.db.password"        -> "",
        "slick.dbs.default.db.connectionPool"  -> "disabled",
        "play.evolutions.db.default.enabled"   -> false,
        "play.evolutions.db.default.autoApply" -> false
      )
      .overrides(
        bind[Authorization].toInstance(authorization),
        bind[PermissionRepository].toInstance(permissions),
        bind[WSClient].toInstance(http),
        bind[MailerClient].toInstance(mailer),
        bind[GitCLI].toInstance(gitCli),
        bind[MarkdownCLI].toInstance(markdown),
        bind[ClientErrorResponse].toInstance(new ClientErrorResponse(Environment.simple(mode = Mode.Prod)))
      )
      .overrides(bindings*)
      .build()

  protected override def beforeEach(): Unit = {
    super.beforeEach()
    reset(authorization, permissions)
    when(authorization.authorize(Some("Bearer test"))).thenReturn(Future.successful(token))
    when(authorization.authorize(None)).thenReturn(Future.failed(new IllegalArgumentException("Missing token")))
    when(permissions.all(CampusId("ald"))).thenReturn(Future.successful(Some((person, admin))))
  }

  protected override def afterEach(): Unit = {
    try verifyNoInteractions(http, mailer, gitCli, markdown)
    finally super.afterEach()
  }

  test("the Play application uses mocked external clients and a JDBC URL that PostgreSQL rejects") {
    assert(app.injector.instanceOf[Authorization] eq authorization)
    assert(app.injector.instanceOf[PermissionRepository] eq permissions)
    assert(app.injector.instanceOf[WSClient] eq http)
    assert(app.injector.instanceOf[MailerClient] eq mailer)
    assert(app.injector.instanceOf[GitCLI] eq gitCli)
    assert(app.injector.instanceOf[MarkdownCLI] eq markdown)
    val configuration = app.configuration
    configuration.get[String]("slick.dbs.default.db.url") shouldBe "jdbc:disabled:tests"
    new org.postgresql.Driver().acceptsURL(configuration.get[String]("slick.dbs.default.db.url")) shouldBe false
    configuration.get[String]("slick.dbs.default.db.connectionPool") shouldBe "disabled"
    configuration.get[Boolean]("play.evolutions.db.default.enabled") shouldBe false
    configuration.get[Boolean]("play.evolutions.db.default.autoApply") shouldBe false
  }
}
