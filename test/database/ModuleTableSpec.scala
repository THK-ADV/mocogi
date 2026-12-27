package database

import java.time.LocalDateTime

import cats.data.NonEmptyList
import database.table.ModuleDbEntry
import database.table.ModuleDraftTable
import database.table.ModuleReviewTable
import database.table.ModuleTable
import database.MyPostgresProfile.api.*
import git.Branch
import models.*
import parsing.types.ModuleContent
import parsing.types.ModuleParticipants
import play.api.libs.json.Json
import service.pipeline.Print

final class ModuleTableSpec extends ExamFixtures {
  protected def idPrefix = 9

  private val timestamp = LocalDateTime.of(2026, 1, 2, 3, 4)

  test("module inserts and updates preserve bilingual content, exam phases and nullable JSON columns") {
    val modules                                     = TableQuery[ModuleTable]
    val (language, season, location, first, second) = TestDb.runSync(
      sql"SELECT language, season, location, first_examiner, second_examiner FROM modules.module LIMIT 1"
        .as[(String, String, String, String, String)]
        .head
    )
    val module = ModuleDbEntry(
      id(1),
      timestamp,
      "Title",
      "T",
      "module",
      4.5,
      language,
      2,
      season,
      ModuleWorkload(1, 2, 3, 4, 5, 6),
      "active",
      location,
      Examiner(first, second),
      NonEmptyList.of("wise_1", "sose_1"),
      Some(ModuleParticipants(3, 20)),
      Some(ModulePrerequisiteEntryProtocol("recommended", List(id(2)))),
      Some(ModulePrerequisiteEntryProtocol("required", Nil)),
      Some(AttendanceRequirement("80%", "lab", "make-up")),
      Some(AssessmentPrerequisite("Math", "theory")),
      ModuleContent("Ziel", "Inhalt", "Methoden", "Literatur", "Hinweise"),
      ModuleContent("Outcome", "Content", "Methods", "Reading", "Notes")
    )
    val cleared = module.copy(
      participants = None,
      recommendedPrerequisites = None,
      requiredPrerequisites = None,
      attendanceRequirement = None,
      assessmentPrerequisite = None
    )
    val row                         = modules.filter(_.id.inSet(Set(module.id)))
    val (inserted, stored, updated) = rollback(for {
      _        <- modules += module
      inserted <- row.result.head
      stored   <- sql"""SELECT learning_outcome_de, module_content_en, learning_methods_de, literature_en,
                             particularities_de, recommended_prerequisites->>'text', required_prerequisites->>'text'
                      FROM modules.module WHERE id = ${module.id.toString}::uuid"""
        .as[(String, String, String, String, String, String, String)]
        .head
      _       <- row.update(cleared)
      updated <- row.result.head
    } yield (inserted, stored, updated))

    inserted shouldBe module
    stored shouldBe (("Ziel", "Content", "Methoden", "Reading", "Hinweise", "recommended", "required"))
    updated shouldBe cleared
  }

  test("drafts with empty key sets and reviews with optional responses round-trip") {
    assume(TestDb.hasDraftEvolution20, "the test database lacks evolution 20")
    val drafts            = TableQuery[ModuleDraftTable]
    val reviews           = TableQuery[ModuleReviewTable]
    val (author, program) = TestDb.runSync(
      sql"SELECT (SELECT id FROM core.identity LIMIT 1), (SELECT id FROM core.study_program LIMIT 1)"
        .as[(String, String)]
        .head
    )
    val draft = ModuleDraft(
      id(3),
      "Title",
      "T",
      author,
      Branch(id(3).toString),
      ModuleDraftSource.Added,
      Json.obj(),
      Print("draft"),
      Set.empty,
      Set.empty,
      None,
      None,
      timestamp
    )
    val pending = ModuleReview[String, String](
      id(4),
      draft.module,
      UniversityRole.SGL,
      ModuleReviewStatus.Pending,
      program,
      None,
      None,
      None
    )
    val answered = pending.copy(
      id = id(5),
      role = UniversityRole.PAV,
      status = ModuleReviewStatus.Rejected,
      comment = Some("Revise"),
      respondedBy = Some(author),
      respondedAt = Some(timestamp)
    )

    val result = rollback(for {
      saved  <- drafts.returning(drafts) += draft
      open   <- reviews.returning(reviews) += pending
      closed <- reviews.returning(reviews) += answered
    } yield (saved, open, closed))

    result shouldBe ((draft, pending, answered))
  }
}
