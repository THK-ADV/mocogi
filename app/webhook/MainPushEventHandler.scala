package webhook

import java.time.LocalDateTime
import javax.inject.Inject

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success

import git.*
import git.api.GitCommitService
import git.api.GitFileService
import logging.errorC
import logging.infoC
import logging.CorrelationId
import org.apache.pekko.actor.Actor
import play.api.libs.json.*
import play.api.Logging
import service.ModuleImportService

final class MainPushEventHandler @Inject() (
    downloadService: GitFileService,
    commitService: GitCommitService,
    importService: ModuleImportService,
    private implicit val repositoryConfig: GitRepositoryConfig,
    implicit val ctx: ExecutionContext
) extends Actor
    with Logging {

  private val invalidCommitId = "0" * 40

  private def parseCommit(json: JsValue, key: String): JsResult[CommitId] =
    (json \ key)
      .validate[String]
      .filter(JsError(s"expected a real commit id for key '$key', but was: '$invalidCommitId'"))(_ != invalidCommitId)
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
    Future.traverse(moduleFiles) { file =>
      val downloaded = for {
        content      <- downloadService.downloadFileContent(file.path, branch)
        lastModified <- commitService.getCommitDate(file.path, repositoryConfig.previewBranch)
      } yield (content, lastModified)
      downloaded.collect {
        case (Some(content), Some(lastModified)) => (file.copy(lastModified = lastModified), content)
        case (Some(content), None)               => (file, content)
      }
    }

  override def receive: Receive = {
    case HandleEvent(json, incomingCorrelationId) =>
      given CorrelationId = incomingCorrelationId
      parse(json) match {
        case JsSuccess((branch, _), _) if branch != repositoryConfig.mainBranch =>
          logger.infoC(s"main push skipped branch=${branch.value} reason=not_main_branch")
        case JsSuccess((branch, Nil), _) =>
          logger.infoC(s"main push skipped branch=${branch.value} reason=empty_changes")
        case JsSuccess((branch, moduleFiles), _) =>
          downloadGitFiles(branch, moduleFiles).flatMap(importService.importModules).onComplete {
            case Success(_) =>
              logger.infoC(s"main push ok branch=${branch.value} moduleFiles=${moduleFiles.size}")
            case Failure(e) =>
              logger.errorC(s"main push failed branch=${branch.value}", e)
          }
        case JsError(errors) =>
          logInvalidPayload(logger, "main push", errors)
      }
  }
}
