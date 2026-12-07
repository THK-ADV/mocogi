package database

import java.util.UUID

import database.MyPostgresProfile.api.*
import database.MyPostgresProfile.MyAPI.getJson
import play.api.libs.json.JsObject
import play.api.libs.json.JsValue
import play.api.libs.json.Json

/** Integration tests of `exams.exam_pool`. */
final class ExamPoolSpec extends ExamFixtures {

  protected def idPrefix = 8

  private val po        = "exam_fixture_pool_po"
  private val module    = id(1)
  private val analysis  = id(101)
  private val algebra   = id(102)
  private val examList  = id(301)
  private val plan      = id(401)
  private val otherPlan = id(402) // of another phase of the semester

  private def listExam(exam: UUID, phases: String*) =
    Json.obj(
      "exam"                -> exam,
      "name"                -> "Klausur",
      "registrationPeriods" -> JsObject(phases.map(_ -> Json.obj("start" -> "2096-12-01", "end" -> "2096-12-15")))
    )

  private val fixtures = DBIO.seq(
    insertPo(po),
    insertModule(module, "Analysis"),
    exam(analysis, "Analysis", module),
    exam(algebra, "Algebra", module),
    sqlu"""INSERT INTO exams.exam_list (id, po, semester, date, url)
           VALUES (${examList.toString}::uuid, $po, 'wise_2096', DATE '2096-10-01', 'fixture.pdf')""",
    sqlu"""INSERT INTO exams.exam_list_entry
             (id, exam_list, module, module_title, module_abbrev, mandatory, po, assessment_methods,
              first_examiner, second_examiner, exam_phases, exams)
           SELECT gen_random_uuid(), ${examList.toString}::uuid, ${module.toString}::uuid, 'Analysis', 'A', TRUE,
                  '[]'::jsonb, '{}', examiner.id, examiner.id, '{wise_1,sose_1}',
                  ${Json.arr(listExam(analysis, "wise_1", "sose_1"), listExam(algebra, "wise_1")).toString}::jsonb
           FROM (SELECT id FROM core.identity ORDER BY id LIMIT 1) examiner""",
    examPlan(plan, "wise_2096", "wise_1"),
    examPlan(otherPlan, "wise_2096", "sose_1")
  )

  /** Exam and phase of the offers in the pool of the plan in the phases, any if empty. */
  private def offers(p: UUID, phases: String*): DBIO[Seq[(UUID, String)]] =
    sql"SELECT exams.exam_pool(${p.toString}::uuid, ${phases.mkString("{", ",", "}")}::text[], '{}')"
      .as[JsValue]
      .head
      .map(_.as[Seq[JsValue]].map(o => ((o \ "exam").as[UUID], (o \ "phase").as[String])))

  test("an exam leaves the pool of a plan with all its phases once it has an appointment in this plan") {
    val (before, sose, planned, other) = rollback(for {
      _       <- fixtures
      before  <- offers(plan)
      sose    <- offers(plan, "sose_1")
      _       <- entryDraft(id(11), otherPlan, algebra, 9, 11)
      _       <- entryDraft(id(12), plan, analysis, 9, 11)
      planned <- offers(plan)
      other   <- offers(otherPlan)
    } yield (before, sose, planned, other))

    before shouldBe Seq(algebra -> "wise_1", analysis -> "sose_1", analysis -> "wise_1")
    sose shouldBe Seq(analysis -> "sose_1")
    // the appointment of algebra in the other plan keeps it in the pool of this one
    planned shouldBe Seq(algebra -> "wise_1")
    other shouldBe Seq(analysis -> "sose_1", analysis -> "wise_1")
  }
}
