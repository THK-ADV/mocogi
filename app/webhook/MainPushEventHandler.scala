package webhook

import java.time.LocalDateTime
import javax.inject.Inject
import javax.inject.Named

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success

import git.*
import git.api.GitCommitService
import git.api.GitFileService
import git.publisher.ModulePublisher
import logging.errorC
import logging.infoC
import logging.warnC
import logging.CorrelationId
import org.apache.pekko.actor.Actor
import org.apache.pekko.actor.ActorRef
import play.api.libs.json.*
import play.api.Logging

final class MainPushEventHandler @Inject() (
    downloadService: GitFileService,
    commitService: GitCommitService,
    @Named("ModulePublisher") modulePublisher: ActorRef,
    private implicit val repositoryConfig: GitRepositoryConfig,
    implicit val ctx: ExecutionContext
) extends Actor
    with Logging {

  private def invalidCommitId = "0000000000000000000000000000000000000000"

  private def parseCommit(json: JsValue, key: String): JsResult[CommitId] =
    json
      .\(key)
      .validate[String]
      .filter(
        JsError(
          s"expected a real commit id for key '$key', but was: '$invalidCommitId'"
        )
      )(
        _ != invalidCommitId
      )
      .map(CommitId.apply)

  /** Module files added or modified by the last commit of the push. */
  private def parseModuleFiles(json: JsValue, lastCommit: CommitId): JsResult[List[ModuleFile]] =
    json.\("commits").validate[JsArray].flatMap {
      _.value.find(_.\("id").asOpt[String].contains(lastCommit.value)) match {
        case Some(commit) =>
          for {
            added     <- commit.\("added").validate[List[String]]
            modified  <- commit.\("modified").validate[List[String]]
            timestamp <- commit.\("timestamp").validate[LocalDateTime]
          } yield (added ++ modified).map(GitFilePath(_)).flatMap(p => p.moduleId.map(ModuleFile(p, _, timestamp)))
        case None => JsError(s"expected commit with id ${lastCommit.value}")
      }
    }

  private def parse(json: JsValue): JsResult[(Branch, List[ModuleFile])] =
    for {
      branch      <- parseBranch(json)
      afterCommit <- parseCommit(json, "after")
      _           <- parseCommit(json, "before")
      files       <- parseModuleFiles(json, afterCommit)
    } yield (branch, files)

  private def downloadGitFiles(
      branch: Branch,
      moduleFiles: List[ModuleFile]
  ): Future[List[(ModuleFile, GitFileContent)]] =
    Future.sequence(moduleFiles.map { file =>
      val downloaded = for {
        content      <- downloadService.downloadFileContent(file.path, branch)
        lastModified <- commitService.getCommitDate(file.path, repositoryConfig.previewBranch)
      } yield (content, lastModified)
      downloaded.collect {
        case (Some(content), Some(lastModified)) => (file.copy(lastModified = lastModified), content)
        case (Some(content), None)               => (file, content)
      }
    })

  override def receive: Receive = {
    case HandleEvent(json, incomingCorrelationId) =>
      given CorrelationId = incomingCorrelationId
      parse(json) match {
        case JsSuccess((branch, moduleFiles), _) =>
          if (branch != repositoryConfig.mainBranch) {
            logger.infoC(s"main push skipped branch=${branch.value} reason=not_main_branch")
          } else {
            if (moduleFiles.isEmpty) {
              logger.infoC(s"main push skipped branch=${branch.value} reason=empty_changes")
            } else {
              downloadGitFiles(branch, moduleFiles).onComplete {
                case Success(moduleFiles) =>
                  modulePublisher ! ModulePublisher.NotifySubscribers(moduleFiles, incomingCorrelationId)
                  logger.infoC(
                    s"main push ok branch=${branch.value} moduleFiles=${moduleFiles.size}"
                  )
                case Failure(e) =>
                  logger.errorC(s"main push failed branch=${branch.value}", e)
              }
            }
          }
        case JsError(errors) =>
          logger.warnC("main push skipped reason=invalid_event_payload")
          logUnhandedEvent(logger, errors)
      }
  }
}
