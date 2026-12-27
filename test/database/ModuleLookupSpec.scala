package database

import java.util.UUID

import scala.concurrent.duration.DurationInt
import scala.concurrent.Await

import database.repo.ModuleRepository
import database.MyPostgresProfile.api.*
import play.api.libs.json.Json

final class ModuleLookupSpec extends ExamFixtures {
  protected def idPrefix = 60

  test("retrieve returns an empty result for an unknown module") {
    val repository = ModuleRepository(TestDb.databaseConfigProvider, summon)
    Await.result(repository.get(id(1)), 30.seconds) shouldBe empty
  }

  private def options(module: UUID) =
    sql"SELECT modules.get_generic_module_options(${module.toString}::uuid)".as[String].head.map(Json.parse)

  test("a concrete module has no generic options") {
    val module = id(2)
    rollback(insertModule(module, "Concrete") >> options(module)) shouldBe Json.arr()
  }

  test("a generic module lists an option shared by two POs only once, with its status") {
    val generic = id(3)
    val option  = id(4)
    val result  = rollback(
      for {
        _    <- insertPo("lookup_a")
        _    <- insertPo("lookup_b")
        _    <- insertModule(generic, "Pool", generic = true)
        _    <- insertModule(option, "Option", active = false)
        _    <- optional(option, "lookup_a", generic, List(1))
        _    <- optional(option, "lookup_b", generic, List(2))
        rows <- options(generic)
      } yield rows
    )
    result shouldBe Json.arr(
      Json.obj("id" -> option, "title" -> "Option", "abbreviation" -> "Option", "status" -> "inactive")
    )
  }
}
