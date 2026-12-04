package database

import database.MyPostgresProfile.api.*
import database.MyPostgresProfile.MyAPI.getJson
import database.MyPostgresProfile.MyAPI.getJsonOption
import play.api.libs.json.JsObject
import play.api.libs.json.JsValue
import play.api.libs.json.Json

/** Integration tests of `courses.course_options` and `courses.course_defaults`. */
final class CourseOptionsSpec extends CourseFixtures {

  protected def idPrefix = 7

  private val poId     = "course_fixture_po"
  private val lecture  = id(1)
  private val exercise = id(2)
  private val courseId = id(101)
  private val bare     = id(102) // without modules
  private val unit     = id(201)
  private val unit2    = id(202)
  private val manager  = "course_fixture_manager"
  private val manager2 = "course_fixture_manager2"

  private val fixtures = DBIO.seq(
    insertPo(poId),
    insertIdentity(manager),
    insertIdentity(manager2),
    insertModule(lecture, "Vorlesung"),
    insertModule(exercise, "Übung"),
    responsible(lecture, manager, "module_management"),
    responsible(lecture, manager2, "module_management"),
    responsible(lecture, manager, "lecturer"),
    responsible(exercise, manager2, "module_management"),
    responsible(exercise, manager, "lecturer"),
    teachingUnits(lecture, unit, unit2),
    teachingUnits(exercise, unit2),
    mandatory(lecture, poId, List(1)),
    mandatory(exercise, poId, List(3)),
    optional(exercise, poId, lecture, List(2)),
    course(courseId, "Fixture", lecture, exercise),
    course(bare, "Fixture leer")
  )

  private def defaults(id: java.util.UUID) =
    sql"SELECT courses.course_defaults(${id.toString}::uuid)".as[Option[JsValue]].head

  test("options carry the modules by id and the union of their managers and teaching units") {
    val options = rollback(fixtures >> sql"SELECT courses.course_options()".as[JsValue].head)
      .as[List[JsObject]]
      .filter(o => Set(courseId, bare).map(_.toString)((o \ "id").as[String]))

    // sorted by name, the arrays of DISTINCT aggregates by value
    options shouldBe List(
      Json.obj(
        "id"               -> courseId,
        "name"             -> "Fixture",
        "abbrev"           -> "Fixture",
        "modules"          -> List(lecture, exercise),
        "moduleManagement" -> List(manager, manager2),
        "teachingUnits"    -> List(unit, unit2)
      ),
      Json.obj(
        "id"               -> bare,
        "name"             -> "Fixture leer",
        "abbrev"           -> "Fixture leer",
        "modules"          -> Json.arr(),
        "moduleManagement" -> Json.arr(),
        "teachingUnits"    -> Json.arr()
      )
    )
  }

  test("defaults are the lecturers and the merged mandatory and optional POs of the modules") {
    val (full, none, unknown) = rollback(for {
      _       <- fixtures
      full    <- defaults(courseId)
      none    <- defaults(bare)
      unknown <- defaults(id(999))
    } yield (full, none, unknown))

    full shouldBe Some(
      Json.obj("lecturers" -> List(manager), "pos" -> Json.arr(po(poId, true, 1, 3), po(poId, false, 2)))
    )
    none shouldBe Some(Json.obj("lecturers" -> Json.arr(), "pos" -> Json.arr()))
    unknown shouldBe None
  }
}
