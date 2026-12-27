package database

import java.util.UUID

import database.MyPostgresProfile.api.*
import database.MyPostgresProfile.MyAPI.getJson
import database.MyPostgresProfile.MyAPI.setUUIDArray
import play.api.libs.json.JsValue
import play.api.libs.json.Json

/** Integration tests of `courses.merge_courses`, `schedule.merge_coinciding_entries` and `schedule.merged_pos`. */
final class MergeCoursesSpec extends CourseFixtures {

  protected def idPrefix = 6

  private val analysis = id(1)
  private val algebra  = id(2)
  private val project  = id(3)
  private val misc     = id(4)
  private val target   = id(101)
  private val source   = id(102) // shares analysis with the target
  private val source2  = id(103)
  private val other    = id(104)
  private val sources  = List(source, source2)
  private val hall     = id(201)
  private val lab      = id(202)
  private val plan     = id(401)
  private val plan2    = id(402)

  /** Series ordered by number, which decides the entry that is kept. */
  private def series(n: Int) = id(300 + n)

  private val coinciding  = List(id(11), id(12), id(13)) // same type, time and rooms in any order
  private val otherRooms  = id(14)
  private val otherType   = id(15)
  private val bare        = List(id(16), id(17))         // coincide without lecturers, only the second has POs
  private val foreign     = id(18)                       // coincides, but of another course
  private val drafts      = List(id(21), id(22))         // coincide in the same plan
  private val otherPlan   = id(23)
  private val booking     = id(31)
  private val liveEntries = coinciding ++ bare ++ List(otherRooms, otherType, foreign)

  private val fixtures = DBIO.seq(
    // live entries need a partition for their semester, like on publication
    sqlu"""CREATE TABLE schedule.schedule_entry_sose_2097 PARTITION OF schedule.schedule_entry
           FOR VALUES FROM ('2097-03-01T00:00:00Z') TO ('2097-09-01T00:00:00Z')""",
    insertModule(analysis, "Analysis"),
    insertModule(algebra, "Algebra"),
    insertModule(project, "Projekt"),
    insertModule(misc, "Misc"),
    course(target, "Analysis", analysis),
    course(source, "Algebra", algebra, analysis),
    course(source2, "Projekt", project),
    course(other, "Misc", misc),
    schedulePlan(plan, "sose_2097"),
    schedulePlan(plan2, "wise_2097"),
    entry(id(11), target, series(1), 9, 11, List(hall, lab), List("b"), List(po("x", true, 3))),
    entry(id(12), source, series(2), 9, 11, List(lab, hall), List("a", "b"), List(po("x", true, 4), po("x", false, 5))),
    entry(id(13), source2, series(3), 9, 11, List(hall, lab), List("c"), List(po("x", true, 3))),
    entry(otherRooms, source, series(4), 9, 11, List(hall)),
    entry(otherType, source2, series(5), 9, 11, List(hall, lab), courseType = "exercise"),
    entry(id(16), source2, series(6), 12, 13, List(hall)),
    entry(id(17), source, series(7), 12, 13, List(hall), pos = List(po("z", true, 1))),
    entry(foreign, other, series(1), 9, 11, List(hall, lab), List("d")),
    entry(id(21), target, series(1), 9, 11, List(hall), List("a"), plan = Some(plan)),
    entry(id(22), source, series(2), 9, 11, List(hall), List("b"), List(po("y", false, 2)), plan = Some(plan)),
    entry(otherPlan, source, series(3), 9, 11, List(hall), List("c"), plan = Some(plan2)),
    teachingBooking(booking, source2, hall)
  )

  private val merge =
    sql"""SELECT courses.merge_courses(${target.toString}::uuid, $sources::uuid[], 'Analysis neu', 'AN', 'first_half')"""
      .as[Option[String]]

  /** Course, lecturers and POs per remaining entry or draft. */
  private def rows(table: String, ids: List[UUID]): DBIO[Map[UUID, (UUID, JsValue, JsValue)]] =
    sql"SELECT id::text, course::text, to_jsonb(lecturer), po FROM #$table WHERE id = ANY ($ids::uuid[])"
      .as[(String, String, JsValue, JsValue)]
      .map(_.map((e, c, l, p) => UUID.fromString(e) -> (UUID.fromString(c), l, p)).toMap)

  /** Physical row versions, which change on every write. */
  private def versions(table: String, ids: List[UUID]) =
    sql"SELECT id::text, ctid::text FROM #$table WHERE id = ANY ($ids::uuid[])".as[(String, String)].map(_.toMap)

  private def merged(pos: JsValue) = sql"SELECT schedule.merged_pos(${pos.toString}::jsonb)".as[JsValue].head

  test("the target gets name, abbrev, phase and the modules of all sources, which are deleted") {
    val (course, modules, remaining) = rollback(for {
      _      <- fixtures
      _      <- merge
      course <- sql"SELECT name, abbrev, phase FROM courses.course WHERE id = ${target.toString}::uuid"
        .as[(String, String, String)]
        .head
      modules   <- sql"SELECT module::text FROM courses.course_module WHERE course = ${target.toString}::uuid".as[String]
      remaining <- sql"SELECT id::text FROM courses.course WHERE id = ANY (${target :: other :: sources}::uuid[])"
        .as[String]
    } yield (course, modules, remaining))

    course shouldBe ("Analysis neu", "AN", "first_half")
    modules.map(UUID.fromString).toSet shouldBe Set(analysis, algebra, project)
    remaining.map(UUID.fromString).toSet shouldBe Set(target, other)
  }

  test("coinciding entries merge into the first by series with the union of lecturers and POs") {
    val result = rollback(fixtures >> merge >> rows("schedule.schedule_entry", liveEntries))

    result shouldBe Map(
      id(11)     -> (target, Json.arr("a", "b", "c"), Json.arr(po("x", true, 3, 4), po("x", false, 5))),
      otherRooms -> (target, Json.arr(), Json.arr()),
      otherType  -> (target, Json.arr(), Json.arr()),
      id(16)     -> (target, Json.arr(), Json.arr(po("z", true, 1))),
      foreign    -> (other, Json.arr("d"), Json.arr())
    )
  }

  test("drafts merge only within the same plan, and teaching bookings point to the target") {
    val (draftRows, bookingCourse) = rollback(for {
      _      <- fixtures
      _      <- merge
      result <- rows("schedule.schedule_entry_draft", otherPlan :: drafts)
      course <- sql"SELECT course::text FROM schedule.booking WHERE id = ${booking.toString}::uuid".as[String].head
    } yield (result, course))

    draftRows shouldBe Map(
      id(21)    -> (target, Json.arr("a", "b"), Json.arr(po("y", false, 2))),
      otherPlan -> (target, Json.arr("c"), Json.arr())
    )
    bookingCourse shouldBe target.toString
  }

  test("merging live entries leaves drafts with the same ids and other start times untouched") {
    val result = rollback(for {
      _      <- fixtures
      _      <- entry(id(11), target, series(8), 9, 11, Nil, List("draft"), plan = Some(plan2))
      _      <- entry(id(12), target, series(9), 14, 16, Nil, plan = Some(plan2))
      _      <- entry(id(12), target, series(9), 14, 16, Nil)
      _      <- merge
      drafts <- rows("schedule.schedule_entry_draft", coinciding)
      live   <- rows("schedule.schedule_entry", List(id(12)))
    } yield (drafts, live))

    result._1 shouldBe Map(
      id(11) -> (target, Json.arr("draft"), Json.arr()),
      id(12) -> (target, Json.arr(), Json.arr())
    )
    result._2.keySet shouldBe Set(id(12))
  }

  test("merging coinciding entries again rewrites nothing") {
    val (before, after) = rollback(for {
      _      <- fixtures
      _      <- merge
      before <- versions("schedule.schedule_entry", liveEntries).zip(
        versions("schedule.schedule_entry_draft", otherPlan :: drafts)
      )
      _     <- sql"SELECT schedule.merge_coinciding_entries(${target.toString}::uuid)".as[Option[String]]
      after <- versions("schedule.schedule_entry", liveEntries).zip(
        versions("schedule.schedule_entry_draft", otherPlan :: drafts)
      )
    } yield (before, after))

    after shouldBe before
  }

  test("merged_pos unions semesters per PO, specialization and mandatory flag, mandatory first") {
    val specialized =
      Json.obj("po" -> "x", "specialization" -> "s", "recommendedSemester" -> List(2), "mandatory" -> true)
    val (result, empty, none) = rollback(for {
      result <- merged(Json.arr(po("y", true), po("x", false, 5), po("x", true, 3), specialized, po("x", true, 3, 1)))
      empty  <- merged(Json.arr())
      none   <- sql"SELECT schedule.merged_pos(NULL)".as[JsValue].head
    } yield (result, empty, none))

    // specializations sort before NULL
    result shouldBe Json.arr(specialized, po("x", true, 1, 3), po("x", false, 5), po("y", true))
    empty shouldBe Json.arr()
    none shouldBe Json.arr()
  }
}
