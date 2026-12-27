package database

import database.MyPostgresProfile.api.*

/** Snapshots for [[database.repo.JSONRepository.genericModuleOptions]]. */
final class GetGenericModuleOptionsSpec extends DatabaseSnapshotSuite {
  for (name, id) <- List(
      "wasp1" -> "8305a1c4-806b-47b9-a99f-e8cebea5211f",
      "wasp2" -> "ed95a06c-c83a-4e5a-92bd-3c6fa960bdcd"
    )
  do
    test(s"get all modules which are an instance of $name") {
      assertSnapshot(s"database/expected/get_generic_module_options/$name.txt") {
        sql"SELECT jsonb_pretty(modules.get_generic_module_options($id::uuid))".as[String].head
      }
    }
}
