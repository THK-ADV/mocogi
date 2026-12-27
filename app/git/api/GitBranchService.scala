package git.api

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import git.Branch
import git.CommitId
import git.GitRepositoryConfig
import play.api.libs.json.JsObject
import play.api.libs.ws.writeableOf_WsBody
import play.api.libs.ws.EmptyBody
import play.api.libs.ws.WSClient
import play.mvc.Http.Status

/**
 * Invariance: one branch per module.
 * Naming convention: module ID.
 */
@Singleton
final class GitBranchService @Inject() (
    protected val ws: WSClient,
    protected val apiConfig: GitApiConfig,
    private val repositoryConfig: GitRepositoryConfig,
    protected implicit val ctx: ExecutionContext
) extends GitService {

  /** Returns the latest commit of `branch`. A missing branch fails with a [[GitApiException]] with status 404. */
  def head(branch: Branch): Future[CommitId] =
    request(s"${branchUrl()}/${branch.value}")
      .get()
      .expect(Status.OK)
      .map(res => CommitId((res.json \ "commit" \ "id").as[String]))

  /** Fetches existing UUID-named GitLab branches across all pages, regardless of merge status. */
  def listModuleBranches(): Future[List[Branch]] =
    getPages(
      request(branchUrl()).withQueryStringParameters(
        "regex"    -> "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$",
        "per_page" -> "100"
      )
    )(_.as[List[JsObject]].map(js => Branch((js \ "name").as[String]))).map(_.flatten)

  def createModuleBranch(moduleId: UUID): Future[Branch] = {
    val branch = Branch(moduleId.toString)
    request(branchUrl())
      .withQueryStringParameters("branch" -> branch.value, "ref" -> repositoryConfig.previewBranch.value)
      .post(EmptyBody)
      .expect(Status.CREATED)
      .map(_ => branch)
  }

  /** Deletes the module branch. A missing branch counts as deleted. */
  def deleteModuleBranch(moduleId: UUID): Future[Unit] = deleteBranch(Branch(moduleId.toString))

  def deleteBranch(branch: Branch): Future[Unit] =
    request(s"${branchUrl()}/${branch.value}").delete().expect(Status.NO_CONTENT, Status.NOT_FOUND).map(_ => ())

  private def branchUrl() = s"${repositoryUrl()}/branches"
}
