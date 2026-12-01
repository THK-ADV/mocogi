package service

import java.util.UUID

import cats.data.NonEmptyList
import models.*
import monocle.syntax.all.*
import org.scalatest.wordspec.AnyWordSpec
import parsing.types.ModuleContent
import parsing.types.ModuleParticipants
import play.api.libs.json.JsObject
import play.api.libs.json.JsValue
import play.api.libs.json.Json
import service.modulediff.ModuleProtocolDiff
import service.modulediff.ModuleProtocolDiff.diff
import service.modulediff.ModuleProtocolDiff.nonEmptyKeys

final class ModuleProtocolDiffSpec extends AnyWordSpec {

  private def uuid(n: Int) = UUID.fromString(f"00000000-0000-0000-0000-$n%012d")

  /** A normalized module where every property is non-empty. */
  private val origin = ModuleProtocol(
    Some(uuid(0)),
    MetadataProtocol(
      "title",
      "abbrev",
      "module",
      5.0,
      "de",
      1,
      "ws",
      ModuleWorkload(1, 2, 3, 4, 5, 6),
      "active",
      "gm",
      Some(ModuleParticipants(1, 10)),
      Some(ModuleRelationProtocol(NonEmptyList.one(uuid(1)))),
      NonEmptyList.of("a", "b"),
      NonEmptyList.of("a", "c"),
      ModuleAssessmentMethodsProtocol(List(ModuleAssessmentMethodEntryProtocol("written-exam", Some(100), Nil))),
      Examiner("a", "b"),
      NonEmptyList.of("ep1", "ep2"),
      ModulePrerequisitesProtocol(
        Some(ModulePrerequisiteEntryProtocol("recommended", List(uuid(2)))),
        Some(ModulePrerequisiteEntryProtocol("required", List(uuid(3))))
      ),
      ModulePOProtocol(
        List(ModulePOMandatoryProtocol("po1", None, List(1), None)),
        List(ModulePOOptionalProtocol("po2", None, uuid(4), false, List(2)))
      ),
      List(uuid(5)),
      Some(AttendanceRequirement("min", "reason", "absence")),
      Some(AssessmentPrerequisite("modules", "reason"))
    ),
    ModuleContent("de_lo", "de_c", "de_tlm", "de_rr", "de_p"),
    ModuleContent("en_lo", "en_c", "en_tlm", "en_rr", "en_p")
  )

  "A Module Protocol Diff" should {

    "apply and report every changed key" in {
      val newP = origin
        .focus(_.metadata.title)
        .replace("new title")
        .focus(_.metadata.ects)
        .replace(1.0)
        .focus(_.metadata.moduleManagement)
        .modify(_ :+ "c")
        .focus(_.metadata.po.mandatory)
        .modify(_ :+ ModulePOMandatoryProtocol("po3", Some("spec"), List(1, 2), None))
        .focus(_.metadata.participants)
        .replace(None)
        .focus(_.metadata.moduleRelation)
        .replace(None)
        .focus(_.metadata.examiner.first)
        .replace("c")
        .focus(_.metadata.examPhases)
        .modify(_ :+ "ep3")
        .focus(_.enContent.content)
        .replace("new content")

      val (updated, keys) = diff(origin, newP, Some(origin), Set.empty)

      assert(updated == newP)
      assert(
        keys == Set(
          "metadata.title",
          "metadata.ects",
          "metadata.moduleManagement",
          "metadata.po.mandatory",
          "metadata.participants",
          "metadata.moduleRelation",
          "metadata.examiner.first",
          "metadata.examPhases",
          "enContent.content"
        )
      )
    }

    "report no keys if nothing changed" in {
      val (updated, keys) = diff(origin, origin, Some(origin), Set.empty)
      assert(updated == origin)
      assert(keys.isEmpty)
    }

    "keep keys of earlier changes" in {
      val existing = origin.focus(_.metadata.title).replace("new title")
      val newP     = existing.focus(_.metadata.abbrev).replace("new abbrev")

      val (updated, keys) = diff(existing, newP, Some(origin), Set("metadata.title"))

      assert(updated == newP)
      assert(keys == Set("metadata.title", "metadata.abbrev"))
    }

    "drop a key once its value is reverted to the origin" in {
      val existing = origin.focus(_.metadata.title).replace("new title")

      val (updated, keys) = diff(existing, origin, Some(origin), Set("metadata.title"))

      assert(updated == origin)
      assert(keys.isEmpty)
    }

    "compare against the normalized origin" in {
      val rawOrigin = origin.focus(_.metadata.lecturers).replace(NonEmptyList.of("c", "a"))
      val existing  = origin.focus(_.metadata.lecturers).modify(_ :+ "d")

      val (_, keys) = diff(existing, origin, Some(rawOrigin), Set("metadata.lecturers"))

      assert(keys.isEmpty)
    }

    "drop stored keys whose values equal the origin" in {
      val (_, keys) = diff(origin, origin, Some(origin), Set("metadata.language"))
      assert(keys.isEmpty)
    }

    "report changes to the origin which are missing in the stored keys" in {
      val existing = origin.focus(_.metadata.ects).replace(1.0)

      val (_, keys) = diff(existing, existing, Some(origin), Set.empty)

      assert(keys == Set("metadata.ects"))
    }

    "report every non-empty key of a new module regardless of the stored keys" in {
      val (_, keys) = diff(origin, origin, None, Set("metadata.title"))
      assert(keys == ModuleProtocolDiff.fields.toSet)
    }

    "report every key of a fully populated module as non-empty" in {
      assert(nonEmptyKeys(origin) == ModuleProtocolDiff.fields.toSet)
    }

    "cover every property of a module" in {
      def leafPaths(js: JsValue, path: String): Seq[String] =
        js match {
          case JsObject(fs) => fs.toSeq.flatMap((k, v) => leafPaths(v, if path.isEmpty then k else s"$path.$k"))
          case _            => Seq(path)
        }
      val uncovered = leafPaths(Json.toJson(origin), "")
        .filterNot(p => p == "id" || ModuleProtocolDiff.fields.exists(k => p == k || p.startsWith(s"$k.")))
      assert(uncovered.isEmpty)
    }
  }
}
