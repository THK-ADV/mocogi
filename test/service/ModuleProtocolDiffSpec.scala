package service

import java.util.UUID

import cats.data.NonEmptyList
import models.*
import monocle.syntax.all.*
import org.scalatest.wordspec.AnyWordSpec
import parsing.metadata.VersionScheme
import parsing.types.ModuleContent
import parsing.types.ModuleParticipants
import parsing.RawModuleParser
import play.api.libs.json.JsObject
import play.api.libs.json.JsValue
import play.api.libs.json.Json
import printing.yaml.MetadataYamlPrinter
import service.modulediff.ModuleProtocolDiff.changedKeys
import service.modulediff.ModuleProtocolDiff.keys
import service.modulediff.ModuleProtocolDiff.modifiedKeys

final class ModuleProtocolDiffSpec extends AnyWordSpec {

  private def uuid(n: Int) = UUID.fromString(f"00000000-0000-0000-0000-$n%012d")

  /** A normalized module where every property is non-empty and every list has several entries. */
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
      ModuleAssessmentMethodsProtocol(
        List(
          ModuleAssessmentMethodEntryProtocol("oral-exam", None, List("p1", "p2")),
          ModuleAssessmentMethodEntryProtocol("written-exam", Some(100), Nil)
        )
      ),
      Examiner("a", "b"),
      NonEmptyList.of("ep1", "ep2"),
      ModulePrerequisitesProtocol(
        Some(ModulePrerequisiteEntryProtocol("recommended", List(uuid(2), uuid(3)))),
        Some(ModulePrerequisiteEntryProtocol("required", List(uuid(3))))
      ),
      ModulePOProtocol(
        List(
          ModulePOMandatoryProtocol("po1", None, List(1, 2), None),
          ModulePOMandatoryProtocol("po2", Some("spec"), List(3), Some(4))
        ),
        List(
          ModulePOOptionalProtocol("po3", None, uuid(4), false, List(2, 3)),
          ModulePOOptionalProtocol("po4", None, uuid(4), true, Nil)
        )
      ),
      List(uuid(5), uuid(6)),
      Some(AttendanceRequirement("min", "reason", "absence")),
      Some(AssessmentPrerequisite("modules", "reason"))
    ),
    ModuleContent("de_lo", "de_c", "de_tlm", "de_rr", "de_p"),
    ModuleContent("en_lo", "en_c", "en_tlm", "en_rr", "en_p")
  )

  /** Clears each property, or replaces it if it is a non-empty list. Whitespace counts as empty after normalization. */
  private val clear: List[(String, ModuleProtocol => ModuleProtocol)] = List(
    "deContent.learningOutcome"            -> (_.focus(_.deContent.learningOutcome).replace(" ")),
    "deContent.content"                    -> (_.focus(_.deContent.content).replace(" ")),
    "deContent.teachingAndLearningMethods" -> (_.focus(_.deContent.teachingAndLearningMethods).replace(" ")),
    "deContent.recommendedReading"         -> (_.focus(_.deContent.recommendedReading).replace(" ")),
    "deContent.particularities"            -> (_.focus(_.deContent.particularities).replace(" ")),
    "enContent.learningOutcome"            -> (_.focus(_.enContent.learningOutcome).replace(" ")),
    "enContent.content"                    -> (_.focus(_.enContent.content).replace(" ")),
    "enContent.teachingAndLearningMethods" -> (_.focus(_.enContent.teachingAndLearningMethods).replace(" ")),
    "enContent.recommendedReading"         -> (_.focus(_.enContent.recommendedReading).replace(" ")),
    "enContent.particularities"            -> (_.focus(_.enContent.particularities).replace(" ")),
    "metadata.title"                       -> (_.focus(_.metadata.title).replace(" ")),
    "metadata.abbrev"                      -> (_.focus(_.metadata.abbrev).replace(" ")),
    "metadata.moduleType"                  -> (_.focus(_.metadata.moduleType).replace("")),
    "metadata.ects"                        -> (_.focus(_.metadata.ects).replace(0)),
    "metadata.language"                    -> (_.focus(_.metadata.language).replace("")),
    "metadata.duration"                    -> (_.focus(_.metadata.duration).replace(0)),
    "metadata.season"                      -> (_.focus(_.metadata.season).replace("")),
    "metadata.workload.lecture"            -> (_.focus(_.metadata.workload.lecture).replace(0)),
    "metadata.workload.seminar"            -> (_.focus(_.metadata.workload.seminar).replace(0)),
    "metadata.workload.practical"          -> (_.focus(_.metadata.workload.practical).replace(0)),
    "metadata.workload.exercise"           -> (_.focus(_.metadata.workload.exercise).replace(0)),
    "metadata.workload.projectSupervision" -> (_.focus(_.metadata.workload.projectSupervision).replace(0)),
    "metadata.workload.projectWork"        -> (_.focus(_.metadata.workload.projectWork).replace(0)),
    "metadata.status"                      -> (_.focus(_.metadata.status).replace("")),
    "metadata.location"                    -> (_.focus(_.metadata.location).replace("")),
    "metadata.participants"                -> (_.focus(_.metadata.participants).replace(None)),
    "metadata.moduleRelation"              -> (_.focus(_.metadata.moduleRelation).replace(None)),
    "metadata.moduleManagement"            -> (_.focus(_.metadata.moduleManagement).replace(NonEmptyList.one("z"))),
    "metadata.lecturers"                   -> (_.focus(_.metadata.lecturers).replace(NonEmptyList.one("z"))),
    "metadata.assessmentMethods.mandatory" -> (_.focus(_.metadata.assessmentMethods.mandatory).replace(Nil)),
    "metadata.examiner.first"              -> (_.focus(_.metadata.examiner.first).replace("")),
    "metadata.examiner.second"             -> (_.focus(_.metadata.examiner.second).replace("")),
    "metadata.examPhases"                  -> (_.focus(_.metadata.examPhases).replace(NonEmptyList.one("z"))),
    "metadata.prerequisites.recommended"   -> (_.focus(_.metadata.prerequisites.recommended).replace(None)),
    "metadata.prerequisites.required"      -> (_.focus(_.metadata.prerequisites.required).replace(None)),
    "metadata.po.mandatory"                -> (_.focus(_.metadata.po.mandatory).replace(Nil)),
    "metadata.po.optional"                 -> (_.focus(_.metadata.po.optional).replace(Nil)),
    "metadata.taughtWith"                  -> (_.focus(_.metadata.taughtWith).replace(Nil)),
    "metadata.attendanceRequirement"       -> (_.focus(_.metadata.attendanceRequirement).replace(None)),
    "metadata.assessmentPrerequisite"      -> (_.focus(_.metadata.assessmentPrerequisite).replace(None)),
  )

  /** Prints and parses the metadata of `p` like the module pipeline does. */
  private def roundtrip(p: ModuleProtocol): ModuleProtocol = {
    val print = new MetadataYamlPrinter(2)
      .printer(VersionScheme(1, "s"))
      .print((p.id.get, p.metadata), new StringBuilder())
      .fold(e => fail(e.toString), _.toString)
    p.copy(metadata = RawModuleParser.metadataParser.parse(print)._1.fold(e => fail(e.toString), _._2))
  }

  private val nonEmptyLists = Set("metadata.moduleManagement", "metadata.lecturers", "metadata.examPhases")

  "A Module Protocol Diff" should {

    "track every property under its own key" in {
      assert(clear.map(_._1).toSet == keys && clear.size == keys.size)
      clear.foreach((key, f) => assert(changedKeys(origin, f(origin)) == Set(key), key))
    }

    "report every key of a fully populated new module" in {
      assert(modifiedKeys(None, origin) == keys)
    }

    "report only non-empty keys of a new module" in {
      clear.foreach { (key, f) =>
        val expected = if (nonEmptyLists(key)) keys else keys - key
        assert(modifiedKeys(None, f(origin)) == expected, key)
      }
    }

    "report the keys in which an existing module differs from its origin" in {
      val changed = origin.focus(_.metadata.title).replace("new title").focus(_.metadata.ects).replace(1.0)
      assert(modifiedKeys(Some(origin), changed) == Set("metadata.title", "metadata.ects"))
    }

    "report no keys for an existing module equal to its origin" in {
      assert(modifiedKeys(Some(origin), origin.copy(id = None)).isEmpty)
    }

    "ignore differences removed by normalization" in {
      val raw = origin
        .focus(_.metadata.title)
        .modify(t => s" $t ")
        .focus(_.metadata.abbrev)
        .modify(a => s" $a ")
        .focus(_.metadata.moduleManagement)
        .modify(_.reverse)
        .focus(_.metadata.lecturers)
        .modify(_.reverse)
        .focus(_.metadata.examPhases)
        .modify(_.reverse)
        .focus(_.metadata.assessmentMethods.mandatory)
        .modify(_.map(_.focus(_.precondition).modify(_.reverse)).reverse)
        .focus(_.metadata.prerequisites.recommended.some)
        .modify(e => e.copy(text = s" ${e.text} ", modules = e.modules.reverse))
        .focus(_.metadata.po.mandatory)
        .modify(_.map(_.focus(_.recommendedSemester).modify(_.reverse)).reverse)
        .focus(_.metadata.po.optional)
        .modify(_.map(_.focus(_.recommendedSemester).modify(_.reverse)).reverse)
        .focus(_.metadata.taughtWith)
        .modify(_.reverse)
        .focus(_.deContent.content)
        .modify(c => s" $c ")
        .focus(_.enContent.learningOutcome)
        .modify(c => s"$c\n")

      assert(raw != origin)
      assert(modifiedKeys(Some(raw), origin).isEmpty)
      assert(modifiedKeys(Some(origin), raw).isEmpty)
    }

    "report no keys for a module that went through git" in {
      val modules = List(
        origin,
        origin
          .focus(_.metadata.moduleRelation)
          .replace(Some(ModuleRelationProtocol(NonEmptyList.of(uuid(7), uuid(1))))),
        origin
          .focus(_.metadata.attendanceRequirement)
          .replace(Some(AttendanceRequirement(" min", "reason ", " absence "))),
        origin
          .focus(_.metadata.assessmentPrerequisite)
          .replace(Some(AssessmentPrerequisite(" modules", "reason "))),
        origin
          .focus(_.metadata.prerequisites)
          .replace(
            ModulePrerequisitesProtocol(
              Some(ModulePrerequisiteEntryProtocol("", Nil)),
              Some(ModulePrerequisiteEntryProtocol(" ", Nil))
            )
          )
      )
      assert(modules.map(p => modifiedKeys(Some(roundtrip(p.normalize())), p)) == modules.map(_ => Set.empty))
    }

    "ignore the order of entries sharing a study program or assessment method" in {
      val entries = origin
        .focus(_.metadata.po.mandatory)
        .replace(
          List(
            ModulePOMandatoryProtocol("po1", Some("a"), List(1), None),
            ModulePOMandatoryProtocol("po1", Some("b"), List(2), None)
          )
        )
        .focus(_.metadata.po.optional)
        .replace(
          List(
            ModulePOOptionalProtocol("po3", None, uuid(4), false, Nil),
            ModulePOOptionalProtocol("po3", None, uuid(5), false, Nil)
          )
        )
        .focus(_.metadata.assessmentMethods.mandatory)
        .replace(
          List(
            ModuleAssessmentMethodEntryProtocol("exam", Some(30), Nil),
            ModuleAssessmentMethodEntryProtocol("exam", Some(70), Nil)
          )
        )
      val reversed = entries
        .focus(_.metadata.po.mandatory)
        .modify(_.reverse)
        .focus(_.metadata.po.optional)
        .modify(_.reverse)
        .focus(_.metadata.assessmentMethods.mandatory)
        .modify(_.reverse)

      assert(changedKeys(entries, reversed).isEmpty)
    }

    "cover every property of a module" in {
      def leafPaths(js: JsValue, path: String): Seq[String] =
        js match {
          case JsObject(fs) => fs.toSeq.flatMap((k, v) => leafPaths(v, if path.isEmpty then k else s"$path.$k"))
          case _            => Seq(path)
        }
      val uncovered = leafPaths(Json.toJson(origin), "")
        .filterNot(p => p == "id" || keys.exists(k => p == k || p.startsWith(s"$k.")))
      assert(uncovered.isEmpty)
    }
  }
}
