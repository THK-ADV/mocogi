package database

import database.MyPostgresProfile.api.*

/** Snapshots for [[database.repo.ModuleUpdatePermissionRepository PersonsWithGrantedUpdatePermission]]. */
final class GetUsersWithGrantedPermissionsSpec extends DatabaseSnapshotSuite {

  for (name, description, id) <- List(
      ("pp", "one granted", "e37c5af9-6076-4f15-8c8b-d206b7091bc0"),
      ("fsios", "none granted", "6d7e31f7-0b9e-4162-be4e-89a977c0a9ed")
    )
  do
    test(s"$name: $description") {
      assertSnapshot(s"database/expected/get_users_granted/$name.txt") {
        sql"SELECT jsonb_pretty(modules.get_users_with_granted_permissions_from_module($id::uuid))".as[String].head
      }
    }
}
