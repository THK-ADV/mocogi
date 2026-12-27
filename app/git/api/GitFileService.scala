package git.api

import java.util.UUID
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import com.google.inject.Inject
import git.*
import models.ModuleProtocol
import ops.toFuture
import parsing.RawModuleParser
import play.api.libs.ws.WSClient
import play.mvc.Http.Status

@Singleton
final class GitFileService @Inject() (
    protected val ws: WSClient,
    protected val apiConfig: GitApiConfig,
    private implicit val repositoryConfig: GitRepositoryConfig,
    protected implicit val ctx: ExecutionContext
) extends GitService {

  /**
   * Downloads the module description from the preview branch of the Git repository.
   */
  def downloadModuleFromPreviewBranch(id: UUID): Future[Option[ModuleProtocol]] =
    downloadModule(id, repositoryConfig.previewBranch)

  /** Downloads and parses a module description from the given branch. */
  def downloadModule(id: UUID, branch: Branch): Future[Option[ModuleProtocol]] =
    for {
      content <- downloadFileContent(GitFilePath(id), branch)
      res     <- content match {
        case Some(content) => RawModuleParser.parser.parse(content.value)._1.map(Some.apply).toFuture
        case None          => Future.successful(None)
      }
    } yield res

  /**
   * Downloads the content of a file from a Git repository branch.
   */
  def downloadFileContent(path: GitFilePath, branch: Branch): Future[Option[GitFileContent]] =
    download(path, branch).map(_.map(_._1))

  /**
   * Downloads the content of a file from a Git repository using a branch or commit ID.
   */
  def download(path: GitFilePath, ref: Branch | CommitId): Future[Option[(GitFileContent, Option[CommitId])]] =
    request(fileUrlRaw(path, ref)).get().expect(Status.OK, Status.NOT_FOUND).map { r =>
      Option.when(r.status == Status.OK)(
        GitFileContent(r.bodyAsBytes.utf8String) -> r.header("X-Gitlab-Last-Commit-Id").map(CommitId.apply)
      )
    }

  /**
   * Checks if a file exists in a specific Git repository branch.
   */
  def fileExists(path: GitFilePath, branch: Branch): Future[Boolean] =
    request(fileUrlRaw(path, branch)).head().expect(Status.OK, Status.NOT_FOUND).map(_.status == Status.OK)

  private def fileUrlRaw(path: GitFilePath, ref: Branch | CommitId) = {
    val refValue = ref match {
      case branch: Branch     => branch.value
      case commitId: CommitId => commitId.value
    }
    s"${repositoryUrl()}/files/${urlEncoded(path)}/raw?ref=$refValue"
  }
}
