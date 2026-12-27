package database

import database.MyPostgresProfile.api.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.BeforeAndAfterAll
import play.api.libs.json.Json

/** Tests `modules.identity_to_json`, whose result the frontend validates strictly. */
final class IdentityToJsonSpec extends AnyFunSuite with Matchers with BeforeAndAfterAll {

  override def beforeAll(): Unit = TestDb.start()

  test("a person without faculties has an empty array of them") {
    val person = TestDb.runSync(
      sql"""SELECT modules.identity_to_json(jsonb_populate_record(NULL::core.identity, '{"kind": "person"}'))::text"""
        .as[String]
        .head
    )
    (Json.parse(person) \ "faculties").get shouldBe Json.arr()
  }
}
