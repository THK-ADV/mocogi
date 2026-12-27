package controllers

import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.duration.*
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal
import scala.util.Failure
import scala.util.Success

import auth.AuthorizationAction
import controllers.actions.UserResolveAction
import database.repo.PermissionRepository
import git.api.GitCommitService
import git.api.GitFileService
import git.api.GitRepositoryService
import git.GitRepositoryConfig
import git.ModuleFile
import logging.errorC
import logging.infoC
import logging.CorrelationId
import permission.AdminCheck
import play.api.cache.Cached
import play.api.libs.json.JsNull
import play.api.libs.json.Json
import play.api.mvc.AbstractController
import play.api.mvc.ControllerComponents
import play.api.Logging
import security.ClientErrorResponse
import service.ModuleImportService

@Singleton
final class GitController @Inject() (
    cc: ControllerComponents,
    downloadService: GitFileService,
    gitRepositoryApiService: GitRepositoryService,
    gitCommitService: GitCommitService,
    importService: ModuleImportService,
    auth: AuthorizationAction,
    repositoryConfig: GitRepositoryConfig,
    cached: Cached,
    val permissionRepository: PermissionRepository,
    val clientErrors: ClientErrorResponse,
    implicit val ctx: ExecutionContext
) extends AbstractController(cc)
    with AdminCheck
    with UserResolveAction
    with Logging {

  def latestModuleUpdate() =
    cached.unlessNoCache(r => r.method + r.uri, 200, 30.minutes) {
      Action.async(_ =>
        gitCommitService
          .getLatestCommitDateOfModulesFolder()
          .map(d => Ok(d.fold(JsNull)(Json.toJson)))
          .recover { case NonFatal(_) => Ok(JsNull) }
      )
    }

  /** Acknowledges the downloads while validation and database import continue in the background. */
  def updateModuleFiles() =
    auth.andThen(resolveUser).andThen(isAdmin).async { _ =>
      given CorrelationId = CorrelationId.random()
      (for {
        paths   <- gitRepositoryApiService.listModuleFiles(repositoryConfig.mainBranch)
        modules <- Future.traverse(paths.filter(_.isModule(using repositoryConfig))) { path =>
          for {
            (content, commit) <- downloadService.download(path, repositoryConfig.mainBranch).collect {
              case Some((content, Some(commit))) => (content, commit)
            }
            lastModified <- gitCommitService.getCommitDate(commit.value)
          } yield {
            val moduleId = path
              .moduleId(using repositoryConfig)
              .getOrElse(throw AssertionError(s"expected module id for ${path.value}"))
            ModuleFile(path, moduleId, lastModified) -> content
          }
        }
      } yield {
        Future.delegate(importService.importModules(modules)).onComplete {
          case Success(_) => logger.infoC(s"admin sync module files ok paths=${paths.size} modules=${modules.size}")
          case Failure(e) => logger.errorC("admin module import failed", e)
        }
        NoContent
      }).recoverWith {
        case NonFatal(e) =>
          logger.errorC("admin sync module files failed", e)
          Future.failed(e)
      }
    }
}
