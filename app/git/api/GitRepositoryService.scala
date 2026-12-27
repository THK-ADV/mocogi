package git.api

import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import git.Branch
import git.CommitId
import git.CompareDiff
import git.GitFilePath
import git.GitRepositoryConfig
import play.api.libs.ws.WSClient
import play.mvc.Http.Status

@Singleton
final class GitRepositoryService @Inject() (
    protected val ws: WSClient,
    protected val apiConfig: GitApiConfig,
    private val repositoryConfig: GitRepositoryConfig,
    protected implicit val ctx: ExecutionContext
) extends GitService {

  /**
   * Compares the file trees of both revisions directly (`git diff from to`), ignoring their merge base, and returns one
   * entry per changed file.
   *
   * GitLab computes the comparison within a time limit. If it is exceeded, GitLab still answers with HTTP 200 but sets
   * `compare_timeout` and returns only the files compared so far. Callers derive which modules differ from this list,
   * so a partial list would silently hide changes. Such a response fails with [[IncompleteComparisonException]]. With
   * `compare_timeout = false` the list of files is complete, although GitLab may still omit the text diff of single
   * large files (empty `diff`).
   *
   * If comparisons regularly become too large, the changed files should instead be derived from the paginated trees
   * (`repository/tree`) of both revisions by comparing the blob IDs of their module files, loading the text diff of a
   * module only on demand.
   */
  def compare(from: CommitId, to: CommitId): Future[List[CompareDiff]] =
    request(s"${repositoryUrl()}/compare")
      .withQueryStringParameters("from" -> from.value, "to" -> to.value, "straight" -> "true")
      .get()
      .expect(Status.OK)
      .map { r =>
        val json = r.json
        if (json \ "compare_timeout").asOpt[Boolean].contains(true) then throw IncompleteComparisonException()
        (json \ "diffs").as[List[CompareDiff]]
      }

  def listModuleFiles(branch: Branch): Future[List[GitFilePath]] =
    getPages(
      request(s"${repositoryUrl()}/tree")
        .withQueryStringParameters("path" -> repositoryConfig.modulesPath, "ref" -> branch.value, "per_page" -> "100")
    )(json => (json \\ "path").map(p => GitFilePath(p.asOpt[String].getOrElse(p.toString)))).map(_.flatten)
}
