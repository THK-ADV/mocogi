package controllers

import models.core.Identity
import models.EmploymentType.Unknown
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import play.api.libs.json.Json

final class IdentityFormatSpec extends AnyWordSpec with Matchers {
  "Identity.writes" should {
    "serialize a student" in {
      val student = Identity.Person(
        "1",
        "lastname",
        "firstname",
        "title",
        List("f1"),
        "p1",
        Some("id"),
        isActive = true,
        Unknown,
        None,
      )
      Identity.writes.writes(student) shouldBe Json.obj(
        "id"             -> "1",
        "lastname"       -> "lastname",
        "firstname"      -> "firstname",
        "title"          -> "title",
        "faculties"      -> Json.arr("f1"),
        "abbreviation"   -> "p1",
        "campusId"       -> "id",
        "isActive"       -> true,
        "employmentType" -> "unknown",
        "kind"           -> "person"
      )
    }

    "serialize an unknown entry" in {
      Identity.writes.writes(Identity.Unknown("1", "unknown user")) shouldBe
        Json.obj("id" -> "1", "label" -> "unknown user", "kind" -> "unknown")
    }

    "serialize a group" in {
      Identity.writes.writes(Identity.Group("1", "group user")) shouldBe
        Json.obj("id" -> "1", "label" -> "group user", "kind" -> "group")
    }
  }
}
