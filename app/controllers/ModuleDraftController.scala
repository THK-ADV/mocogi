package controllers

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import auth.AuthorizationAction
import controllers.actions.*
import controllers.json.JsonNullWritable
import controllers.json.ModuleJson
import controllers.ModuleDraftController.VersionSchemeHeader
import database.repo.PermissionRepository
import git.GitWebConfig
import logging.CorrelationId
import models.*
import permission.ModuleDraftCheck
import play.api.i18n.I18nSupport
import play.api.i18n.Messages
import play.api.libs.json.*
import play.api.mvc.AbstractController
import play.api.mvc.AnyContent
import play.api.mvc.ControllerComponents
import play.api.Logging
import security.ClientErrorResponse
import service.*
import service.pipeline.PipelineError.parsingErrorWrites

@Singleton
final class ModuleDraftController @Inject() (
    cc: ControllerComponents,
    val moduleDraftService: ModuleDraftService,
    val moduleDraftReviewService: ModuleReviewService,
    val moduleCreationService: ModuleCreationService,
    val auth: AuthorizationAction,
    val moduleUpdatePermissionService: ModuleUpdatePermissionService,
    val permissionRepository: PermissionRepository,
    gitWebConfig: GitWebConfig,
    val clientErrors: ClientErrorResponse,
    implicit val ctx: ExecutionContext
) extends AbstractController(cc)
    with ModuleDraftCheck
    with UserResolveAction
    with JsonNullWritable
    with I18nSupport
    with Logging {

  def checkModuleDraftBranchConsistency() =
    auth.andThen(resolveUser).andThen(canCheckBranchConsistency).async { _ =>
      moduleDraftService.checkBranchConsistency().map(Ok(_))
    }

  // /my-modules
  def moduleDrafts() =
    auth.andThen(resolveUser).async { (r: UserRequest[AnyContent]) =>
      moduleUpdatePermissionService.allModulesForUser(r.request.campusId, r.permissions).map { moduleJs =>
        var js = moduleJs
        r.accreditationPOs.foreach(accreditationPOs => js = js + ("accreditationPOs" -> Json.toJson(accreditationPOs)))
        r.permissions.modulePermissions.foreach(pos => js = js + ("pos" -> Json.toJson(pos)))
        Ok(js)
      }
    }

  // Returns module draft state to check if the user can edit the module
  def getModuleDraft(moduleId: UUID) =
    auth.andThen(resolveUser).andThen(canEditModule(moduleId)).async { _ =>
      moduleDraftService.getByModuleOpt(moduleId).map(draft => Ok(Json.toJson(draft.state())))
    }

  // Returns changed module draft keys for module edit
  def keys(moduleId: UUID) =
    auth.andThen(resolveUser).andThen(canEditModule(moduleId)).async { request =>
      moduleDraftService
        .getByModuleOpt(moduleId)
        .map { draft =>
          val messages             = request.messages
          val (reviewed, modified) = draft
            .map(d =>
              (
                d.keysToBeReviewed.map(moduleKeyToJson(_, messages)),
                d.modifiedKeys.map(moduleKeyToJson(_, messages))
              )
            )
            .getOrElse((Set.empty, Set.empty))
          Ok(
            Json.obj(
              "keysToBeReviewed" -> reviewed,
              "modifiedKeys"     -> modified
            )
          )
        }
    }

  def mergeRequestUrl(moduleId: UUID) =
    auth.andThen(resolveUser).andThen(canEditModule(moduleId)).async { _ =>
      moduleDraftService
        .getMergeRequestId(moduleId)
        .map {
          case Some(id) => Ok(JsString(s"${gitWebConfig.repoUrl}/-/merge_requests/${id.value}/diffs?view=parallel"))
          case None     => NotFound
        }
    }

  // Create new Module
  def create() =
    auth(parse.json[ModuleJson])
      .andThen(resolveUser)
      .andThen(canCreateModule)
      .andThen(new VersionSchemeAction(VersionSchemeHeader))
      .async { (r: VersionSchemeRequest[ModuleJson]) =>
        val protocol = r.body.toProtocol
        for {
          moduleDraft <- moduleDraftService.createNew(protocol, r.request.person, r.versionScheme)
          result      <- moduleDraft match {
            case Left(err)          => Future.successful(BadRequest(Json.toJson(err)))
            case Right(moduleDraft) =>
              val module = CreatedModule(
                moduleDraft.module,
                moduleDraft.moduleTitle,
                moduleDraft.moduleAbbrev,
                protocol.metadata.moduleManagement.toList,
                protocol.metadata.ects,
                protocol.metadata.moduleType,
                protocol.metadata.po.mandatory.map(_.fullPo),
                protocol.metadata.po.optional.map(_.fullPo),
              )
              moduleCreationService
                .createOrUpdateWithPermissions(module)
                .map(_ => Created(Json.obj("id" -> module.module)))
          }
        } yield result
      }

  // TODO: update module permission using module management information
  // Update the module
  def createOrUpdateModuleDraft(moduleId: UUID) =
    auth(parse.json[ModuleJson])
      .andThen(resolveUser)
      .andThen(canEditModule(moduleId))
      .andThen(new VersionSchemeAction(VersionSchemeHeader))
      .async { (r: VersionSchemeRequest[ModuleJson]) =>
        for {
          canApproveModule <- moduleDraftReviewService.canApproveModule(
            moduleId,
            r.request.person.id,
            r.request.permissions
          )
          res <- moduleDraftService.createOrUpdate(
            ModuleUpdateRequest(
              moduleId,
              r.body.toProtocol,
              r.request.person,
              canApproveModule,
              r.versionScheme
            )
          )
        } yield res match {
          case Left(err) => BadRequest(Json.toJson(err))
          case Right(_)  => NoContent
        }
      }

  // Deletes the merge request, all reviews, the branch and module draft which are associated with the module id
  def deleteModuleDraft(moduleId: UUID) =
    auth.andThen(resolveUser).andThen(canEditModule(moduleId)).async { _ =>
      given CorrelationId = CorrelationId.random()
      for {
        _ <- moduleDraftReviewService.delete(moduleId)
        _ <- moduleDraftService.delete(moduleId)
      } yield NoContent
    }

  private def moduleKeyToJson(key: String, messages: Messages): JsValue =
    val normalizedKey = key // ModuleKey.normalizeKeyValue(key)
    Json.obj(
      "id"    -> normalizedKey,
      "label" -> messages(s"$normalizedKey.label"),
      "desc"  -> messages(s"$normalizedKey.desc")
    )
}

object ModuleDraftController {
  val VersionSchemeHeader = "Mocogi-Version-Scheme"
}
