package database

import java.util.UUID

import database.MyPostgresProfile.api.*
import play.api.libs.json.JsNull
import play.api.libs.json.JsValue
import play.api.libs.json.Json

/** Course and schedule fixtures on top of [[ExamFixtures]], staged in a transaction that is always rolled back. */
trait CourseFixtures extends ExamFixtures {

  protected def course(course: UUID, name: String, modules: UUID*): DBIO[Int] =
    sqlu"""INSERT INTO courses.course (id, name, abbrev, phase)
           VALUES (${course.toString}::uuid, $name, $name, 'full')""" >>
      DBIO
        .sequence(
          modules.map(m => sqlu"""INSERT INTO courses.course_module (course, module)
                   VALUES (${course.toString}::uuid, ${m.toString}::uuid)""")
        )
        .map(_.sum)

  protected def insertIdentity(identity: String): DBIO[Int] =
    sqlu"""INSERT INTO core.identity
           SELECT (jsonb_populate_record(i, jsonb_build_object('id', $identity))).* FROM core.identity i LIMIT 1"""

  protected def responsible(module: UUID, identity: String, responsibility: String): DBIO[Int] =
    sqlu"""INSERT INTO modules.module_responsibility (module, identity, responsibility_type)
           VALUES (${module.toString}::uuid, $identity, $responsibility)"""

  protected def teachingUnits(module: UUID, units: UUID*): DBIO[Int] =
    sqlu"""INSERT INTO schedule.module_teaching_unit (module, teaching_units)
           VALUES (${module.toString}::uuid, ${units.mkString("{", ",", "}")}::uuid[])"""

  protected def schedulePlan(plan: UUID, semester: String): DBIO[Int] =
    sqlu"""INSERT INTO schedule.plan_draft (id, kind, semester, created_at, updated_at)
           VALUES (${plan.toString}::uuid, 'schedule', $semester, LOCALTIMESTAMP, LOCALTIMESTAMP)"""

  /** A PO assignment of a schedule entry. */
  protected def po(po: String, mandatory: Boolean, semesters: Int*): JsValue =
    Json.obj("po" -> po, "specialization" -> JsNull, "recommendedSemester" -> semesters, "mandatory" -> mandatory)

  /**
   * A live schedule entry, or a draft of the plan, on 20 April 2097 from `from` to `to` o'clock UTC.
   */
  protected def entry(
      entry: UUID,
      course: UUID,
      series: UUID,
      from: Int,
      to: Int,
      rooms: List[UUID],
      lecturer: List[String] = Nil,
      pos: List[JsValue] = Nil,
      courseType: String = "lecture",
      plan: Option[UUID] = None
  ): DBIO[Int] = {
    // the plan is a UUID, so splicing it is safe
    val (table, planColumn, planValue) = plan.fold(("schedule.schedule_entry", "", ""))(p =>
      ("schedule.schedule_entry_draft", ", plan_draft", s", '$p'::uuid")
    )
    sqlu"""INSERT INTO #$table (id, series_id, course, course_type, "start", "end", rooms, lecturer, po#$planColumn)
           VALUES (${entry.toString}::uuid, ${series.toString}::uuid, ${course.toString}::uuid, $courseType,
                   '2097-04-20T00:00:00Z'::timestamptz + make_interval(hours => $from),
                   '2097-04-20T00:00:00Z'::timestamptz + make_interval(hours => $to),
                   ${rooms.mkString("{", ",", "}")}::uuid[], ${lecturer.mkString("{", ",", "}")}::text[],
                   ${Json.toJson(pos).toString}::jsonb#$planValue)"""
  }

  protected def teachingBooking(booking: UUID, course: UUID, room: UUID): DBIO[Int] =
    sqlu"""INSERT INTO schedule.booking
             (id, kind, series_id, "start", "end", title, created_by, rooms, lecturer, course_type, po, course)
           VALUES (${booking.toString}::uuid, 'teaching', gen_random_uuid(),
                   '2097-04-21T09:00:00Z', '2097-04-21T10:00:00Z', 'Fixture', 'fixture',
                   ${s"{$room}"}::uuid[], '{fixture}', 'lecture', ${Json.arr(po("fixture", true)).toString}::jsonb,
                   ${course.toString}::uuid)"""
}
