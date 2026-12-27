package git.api

import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import git.*
import models.core.Identity
import models.JsonParseException
import play.api.libs.json.*
import play.api.libs.ws.writeableOf_JsValue
import play.api.libs.ws.WSClient
import play.mvc.Http.Status
import service.pipeline.Print

@Singleton
final class GitCommitService @Inject() (
    protected val ws: WSClient,
    private val fileService: GitFileService,
    protected val apiConfig: GitApiConfig,
    private val commitConfig: GitCommitConfig,
    private implicit val repositoryConfig: GitRepositoryConfig,
    protected implicit val ctx: ExecutionContext
) extends GitService {

  /** Commits the module file, creating it if it does not exist in `branch` yet. */
  def commit(
      branch: Branch,
      author: Identity.Person,
      message: String,
      moduleId: UUID,
      print: Print
  ): Future[CommitId] = {
    val filePath = GitFilePath(moduleId)
    for {
      exists <- fileService.fileExists(filePath, branch)
      action = if exists then GitCommitActionType.Update else GitCommitActionType.Create
      res <- commit(branch, author, message, Seq(GitCommitAction(action, filePath, print.value)), None)
    } yield res
  }

  /**
   * Returns the content for a module that has been modified in the given commit. This method assumes that there are
   * only module changes and a single diff.
   */
  def getLatestModuleFromCommit(
      sha: String,
      branch: Branch,
      module: UUID
  ): Future[Option[(GitFileContent, CommitDiff)]] =
    getCommitDiff(sha).map(_.collectFirst { case d if d.newPath.moduleId.contains(module) => d }).flatMap {
      case Some(c) => fileService.download(c.newPath, branch).map(_.map(_._1 -> c))
      case None    => Future.successful(None)
    }

  /**
   * Returns the content for all modules that has been modified in the given commit.
   * Deleted Files are not handled
   */
  def getAllModulesFromCommit(sha: String, branch: Branch): Future[List[(GitFileContent, CommitDiff)]] =
    for
      commits   <- getCommitDiff(sha)
      downloads <- Future.sequence(commits.collect {
        case cd if cd.newPath.isModule && !cd.isDeleted =>
          fileService.download(cd.newPath, branch).collect { case Some((c, _)) => (c, cd) }
      })
    yield downloads

  /** Date of the last commit on main that changed the modules folder. */
  def getLatestCommitDateOfModulesFolder(): Future[Option[LocalDateTime]] =
    getCommitDate(GitFilePath(repositoryConfig.modulesPath), repositoryConfig.mainBranch)

  /** Date of the last commit in `branch` that changed `path`. */
  def getCommitDate(path: GitFilePath, branch: Branch): Future[Option[LocalDateTime]] =
    request(commitUrl())
      .withQueryStringParameters("path" -> path.value, "ref_name" -> branch.value, "per_page" -> "1")
      .get()
      .expect(Status.OK)
      .map(r => (r.json \ 0 \ "committed_date").asOpt[LocalDateTime])

  def getCommitDate(sha: String): Future[LocalDateTime] =
    request(s"${commitUrl()}/$sha").get().expect(Status.OK).map { r =>
      (r.json \ "committed_date").validate[LocalDateTime].fold(errors => throw JsonParseException(errors), identity)
    }

  /**
   * Returns file versions along the branch's first-parent history since the cut-off date.
   * Merge commits represent publication dates rather than the dates of merged changes.
   * Preserves the history endpoint's oldest-page-first order. Missing content represents a deleted file.
   */
  def getAllVersionsOfFile(path: GitFilePath, branch: Branch, since: LocalDate): Future[List[FileVersion]] =
    getPages(
      request(commitUrl()).withQueryStringParameters(
        "path"         -> path.value,
        "ref_name"     -> branch.value,
        "first_parent" -> "true",
        "since"        -> since.toString,
        "per_page"     -> "100"
      )
    ) { json =>
      json.asOpt[List[JsValue]].getOrElse(Nil).flatMap { js =>
        for
          id   <- (js \ "id").asOpt[String]
          date <- (js \ "committed_date").asOpt[LocalDateTime]
        yield (CommitId(id), date)
      }
    }.flatMap { pages =>
      Future.traverse(pages.reverse.flatten) { (commitId, date) =>
        fileService.download(path, commitId).map(content => FileVersion(commitId, date, content.map(_._1)))
      }
    }

  /** Creates `branch` from the revision `start` with a single commit. Fails if `branch` already exists. */
  def commitToNewBranch(
      branch: Branch,
      start: CommitId,
      author: Identity.Person,
      message: String,
      actions: Seq[GitCommitAction]
  ): Future[CommitId] = commit(branch, author, message, actions, Some(start))

  private def commit(
      branch: Branch,
      author: Identity.Person,
      message: String,
      actions: Seq[GitCommitAction],
      start: Option[CommitId]
  ): Future[CommitId] = {
    val body: JsValue = Json.obj(
      "branch"         -> branch.value,
      "commit_message" -> message,
      "author_email"   -> author.email.getOrElse(commitConfig.fallbackAuthorEmail),
      "author_name"    -> author.fullName,
      "actions"        -> actions.map { a =>
        val action = Json.obj("action" -> a.action.id, "file_path" -> a.filePath.value)
        if a.action == GitCommitActionType.Delete then action else action + ("content" -> JsString(a.fileContent))
      }
    ) ++ start.fold(Json.obj())(c => Json.obj("start_sha" -> c.value))
    request(commitUrl()).post(body).expect(Status.CREATED).map(res => CommitId((res.json \ "id").as[String]))
  }

  private def getCommitDiff(sha: String): Future[List[CommitDiff]] =
    getPages(request(s"${commitUrl()}/$sha/diff"))(_.asOpt[List[CommitDiff]].getOrElse(Nil)).map(_.reverse.flatten)

  private def commitUrl() = s"${repositoryUrl()}/commits"
}
