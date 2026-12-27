package auth

import java.security.interfaces.RSAPublicKey
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.util.Base64

import scala.collection.concurrent.TrieMap
import scala.concurrent.duration.*
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.reflect.ClassTag

import org.apache.pekko.Done
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.when
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.mockito.MockitoSugar
import pdi.jwt.JwtAlgorithm
import pdi.jwt.JwtHeader
import pdi.jwt.JwtJson
import play.api.cache.AsyncCacheApi
import play.api.libs.json.JsValue
import play.api.libs.json.Json
import play.api.libs.ws.WSClient
import play.api.libs.ws.WSRequest
import play.api.libs.ws.WSResponse

final class JwtAuthorizationSpec extends AnyFunSuite with Matchers with MockitoSugar {

  private given ExecutionContext = ExecutionContext.global

  private val config  = KeycloakConfig("https://keycloak.example/certs", "https://keycloak.example")
  private val oldPair = newPair()
  private val pair    = newPair()

  test("accepts a token signed with a key that was rotated in after the key set was cached") {
    val cache = new MapCache
    Keycloak(cache, 200 -> jwks("old" -> oldPair)).authorize("old", oldPair) shouldBe a[Token.ServiceToken]

    Keycloak(cache, 200 -> jwks("new" -> pair)).authorize("new", pair) shouldBe a[Token.ServiceToken]
  }

  test("requests the key set once for many unknown key ids and keeps accepting known ones") {
    val cache = new MapCache
    Keycloak(cache, 200 -> jwks("known" -> pair)).authorize("known", pair)

    val failing = Keycloak(cache, 500 -> Json.obj("error" -> "unknown_error"))
    (1 to 20).foreach(i => an[Exception] should be thrownBy failing.authorize(s"random-$i", oldPair))
    failing.authorize("known", pair) shouldBe a[Token.ServiceToken]
    failing.verifyRequests(1)
  }

  test("does not cache an error response") {
    val cache = new MapCache
    an[Exception] should be thrownBy
      Keycloak(cache, 500 -> Json.obj("error" -> "unknown_error")).authorize("key", pair)

    Keycloak(cache, 200 -> jwks("key" -> pair)).authorize("key", pair) shouldBe a[Token.ServiceToken]
  }

  /** Authorization against a Keycloak with a fixed response. Instances can share a cache, but not the refetch limit. */
  private final class Keycloak(cache: AsyncCacheApi, response: (Int, JsValue)) {
    private val request       = mock[WSRequest]
    private val ws            = mock[WSClient]
    private val wsResponse    = mock[WSResponse]
    private val authorization = JwtAuthorization(ws, cache, config)
    when(ws.url(config.jwksUrl)).thenReturn(request)
    when(request.get()).thenReturn(Future.successful(wsResponse))
    when(wsResponse.status).thenReturn(response._1)
    when(wsResponse.json).thenReturn(response._2)

    def authorize(kid: String, key: KeyPair): Token = {
      val claims = Json.obj(
        "iss"          -> config.issuer,
        "username"     -> "service-account-test",
        "realm_access" -> Json.obj("roles" -> Json.arr())
      )
      val token = JwtJson.encode(
        JwtHeader(Some(JwtAlgorithm.RS256), Some("JWT"), None, Some(kid)).toJson,
        claims.toString,
        key.getPrivate,
        JwtAlgorithm.RS256
      )
      Await.result(authorization.authorize(Some(s"Bearer $token")), 5.seconds)
    }

    def verifyRequests(count: Int): Unit = verify(request, times(count)).get()
  }

  private def newPair() = {
    val generator = KeyPairGenerator.getInstance("RSA")
    generator.initialize(2048)
    generator.generateKeyPair()
  }

  private def jwks(keys: (String, KeyPair)*) = {
    def encode(n: java.math.BigInteger) = Base64.getUrlEncoder.withoutPadding.encodeToString(n.toByteArray)
    Json.obj("keys" -> keys.map { (kid, key) =>
      val public = key.getPublic.asInstanceOf[RSAPublicKey]
      Json.obj("kid" -> kid, "n" -> encode(public.getModulus), "e" -> encode(public.getPublicExponent))
    })
  }

  private final class MapCache extends AsyncCacheApi {
    private val entries = TrieMap.empty[String, Any]

    def set(key: String, value: Any, expiration: Duration): Future[Done] = {
      entries.update(key, value)
      Future.successful(Done)
    }
    def get[T: ClassTag](key: String): Future[Option[T]] = Future.successful(entries.get(key).map(_.asInstanceOf[T]))
    def remove(key: String): Future[Done]                = {
      entries.remove(key)
      Future.successful(Done)
    }
    def removeAll(): Future[Done] = {
      entries.clear()
      Future.successful(Done)
    }
    def getOrElseUpdate[A: ClassTag](key: String, expiration: Duration)(orElse: => Future[A]): Future[A] =
      entries.get(key).fold(orElse.map { a => entries.update(key, a); a })(a => Future.successful(a.asInstanceOf[A]))
  }
}
