package git

/** Keep the status IDs in sync with `get_modules_for_user` in functions.sql. */
enum MergeRequestStatus(val id: String) {
  case Open     extends MergeRequestStatus("open")
  case Closed   extends MergeRequestStatus("closed")
  case Merged   extends MergeRequestStatus("merged")
  case Approved extends MergeRequestStatus("approved")

  override def toString = id
}

object MergeRequestStatus {
  def apply(id: String): MergeRequestStatus = values.find(_.id == id).getOrElse(throw MatchError(id))
}
