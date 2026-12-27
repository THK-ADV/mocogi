package git

/** `id` is the action name in the GitLab commits API. */
enum GitCommitActionType(val id: String) {
  case Create extends GitCommitActionType("create")
  case Delete extends GitCommitActionType("delete")
  case Update extends GitCommitActionType("update")

  override def toString = id
}
