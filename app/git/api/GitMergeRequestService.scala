package git.api

import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import git.*
import play.api.libs.json.JsObject
import play.api.libs.json.JsValue
import play.api.libs.ws.writeableOf_WsBody
import play.api.libs.ws.EmptyBody
import play.api.libs.ws.WSClient
import play.mvc.Http.Status

@Singleton
final class GitMergeRequestService @Inject() (
    protected val ws: WSClient,
    protected val apiConfig: GitApiConfig,
    protected implicit val ctx: ExecutionContext
) extends GitService {

  /** Returns the five most recently created matching MR titles for the source branch, regardless of state. */
  def latestTitles(sourceBranch: Branch, search: String): Future[List[String]] =
    request(mergeRequestUrl)
      .withQueryStringParameters(
        "source_branch" -> sourceBranch.value,
        "state"         -> "all",
        "scope"         -> "all",
        "search"        -> search,
        "in"            -> "title",
        "order_by"      -> "created_at",
        "sort"          -> "desc",
        "per_page"      -> "5"
      )
      .get()
      .expect(Status.OK)
      .map(_.json.as[List[JsObject]].map(js => (js \ "title").as[String]))

  def create(
      sourceBranch: Branch,
      targetBranch: Branch,
      title: String,
      description: String,
      needsApproval: Boolean,
      labels: List[String]
  ): Future[(MergeRequestId, MergeRequestStatus)] =
    request(mergeRequestUrl)
      .withQueryStringParameters(
        "source_branch"          -> sourceBranch.value,
        "target_branch"          -> targetBranch.value,
        "title"                  -> title,
        "description"            -> description,
        "remove_source_branch"   -> true.toString,
        "squash_on_merge"        -> true.toString,
        "squash"                 -> true.toString,
        "approvals_before_merge" -> (if (needsApproval) 1 else 0).toString,
        "labels"                 -> labels.mkString(",")
      )
      .post(EmptyBody)
      .expect(Status.CREATED)
      .map(res => (MergeRequestId((res.json \ "iid").as[Int]), MergeRequestStatus.Open))

  /** Deletes the merge request. A missing one counts as deleted, so that retrying a partially failed deletion succeeds. */
  def delete(id: MergeRequestId): Future[Unit] =
    request(url(id)).delete().expect(Status.NO_CONTENT, Status.NOT_FOUND).map(_ => ())

  def close(id: MergeRequestId): Future[MergeRequestStatus] =
    request(url(id))
      .withQueryStringParameters("state_event" -> "close")
      .put(EmptyBody)
      .expect(Status.OK)
      .map(_ => MergeRequestStatus.Closed)

  def approve(id: MergeRequestId): Future[MergeRequestStatus] =
    request(s"${url(id)}/approve").post(EmptyBody).expect(Status.CREATED).map(_ => MergeRequestStatus.Approved)

  /** With `sha`, GitLab only merges if the source branch still points to the checked commit. */
  def merge(id: MergeRequestId, sha: Option[CommitId] = None): Future[MergeRequestStatus] =
    request(s"${url(id)}/merge")
      .withQueryStringParameters(
        (Seq("squash" -> "true", "should_remove_source_branch" -> "true") ++ sha.map("sha" -> _.value))*
      )
      .put(EmptyBody)
      .expect(Status.OK)
      .map(_ => MergeRequestStatus.Merged)

  def comment(id: MergeRequestId, body: String): Future[Unit] =
    request(s"${url(id)}/notes")
      .withQueryStringParameters("body" -> body)
      .post(EmptyBody)
      .expect(Status.CREATED)
      .map(_ => ())

  def get(id: MergeRequestId): Future[JsValue] = request(url(id)).get().expect(Status.OK).map(_.json)

  /**
   * Returns the new paths of the changed files of the MR, so a detected rename (git pairs a deleted and a similar added
   * file) points to the existing file. Fails on truncated or invalid diffs, as checks would miss files.
   * With `sha`, also requires the diff version to match the commit used for downloads and merging.
   */
  def getChanges(mergeRequestId: MergeRequestId, sha: Option[CommitId] = None): Future[List[GitFilePath]] =
    request(s"${url(mergeRequestId)}/changes").get().expect(Status.OK).map { res =>
      val json = res.json
      if (json \ "overflow").asOpt[Boolean].contains(true) then
        throw IllegalStateException(s"Changes of MR ${mergeRequestId.value} exceed GitLab's diff limits")
      sha.foreach { expected =>
        val actual = (json \ "diff_refs" \ "head_sha").as[String]
        require(
          actual == expected.value,
          s"Changes of MR ${mergeRequestId.value} belong to commit $actual, expected ${expected.value}"
        )
      }
      (json \ "changes").as[List[JsObject]].map(js => GitFilePath((js \ "new_path").as[String]))
    }

  private def mergeRequestUrl = s"${projectsUrl()}/merge_requests"

  private def url(id: MergeRequestId) = s"$mergeRequestUrl/${id.value}"
}
