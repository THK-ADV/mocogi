package database

import database.MyPostgresProfile.api.*

/** Snapshots for [[database.repo.PermissionRepository]] → `modules.get_user_info`. */
final class GetUserInfoSpec extends DatabaseSnapshotSuite {

  for (name, user, campus) <- List(
      ("pav", "dga", "dgaida2"),
      ("sgl", "rba", "rbartnik"),
      ("mv", "cko", "ckohls"),
      ("rejected review", "lkoe", "lkoehler"),
      ("pending review", "nmo", "nmuell22")
    )
  do
    test(name) {
      assertSnapshot(s"database/expected/get_user_info/${name.replace(' ', '_')}.txt") {
        sql"SELECT jsonb_pretty(to_jsonb(t.*)) FROM modules.get_user_info($user, $campus) t".as[String].head
      }
    }
}
