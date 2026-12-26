package git

import java.util.UUID

import scala.util.control.NonFatal

case class GitFilePath(value: String) extends AnyVal {
  override def toString = value

  def moduleId(implicit config: GitRepositoryConfig): Option[UUID] = {
    val prefix = GitFilePath.modulePrefix
    val suffix = GitFilePath.moduleFileExt
    if (value.startsWith(prefix) && value.endsWith(suffix)) {
      try Some(UUID.fromString(value.stripPrefix(prefix).stripSuffix(suffix)))
      catch { case NonFatal(_) => None }
    } else None
  }

  def isModule(implicit config: GitRepositoryConfig): Boolean =
    value.startsWith(config.modulesPath) && value.endsWith(GitFilePath.moduleFileExt)
}

object GitFilePath {
  private def modulePrefix(implicit config: GitRepositoryConfig) = s"${config.modulesPath}/"

  private def moduleFileExt = ".md"

  def apply(moduleId: UUID)(implicit config: GitRepositoryConfig): GitFilePath =
    GitFilePath(s"$modulePrefix${moduleId.toString}$moduleFileExt")

  def moduleCompanionPath(moduleId: UUID, po: String)(implicit config: GitRepositoryConfig): GitFilePath =
    GitFilePath(s"${config.moduleCompanionsPath}/${moduleId.toString}_$po$moduleFileExt")
}
