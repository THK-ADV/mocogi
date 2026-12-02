package service

import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal
import scala.util.Failure
import scala.util.Success

import cats.data.EitherT
import database.repo.ModuleDraftRepository
import git.api.GitBranchService
import git.api.GitCommitService
import git.api.GitFileService
import git.GitWebConfig
import git.MergeRequestId
import logging.errorC
import logging.infoC
import logging.CorrelationId
import models.*
import models.core.Identity
import ops.continueIf
import ops.toFuture
import parsing.metadata.VersionScheme
import parsing.RawModuleParser
import play.api.libs.json.*
import play.api.Logging
import service.modulediff.ModuleProtocolDiff.changedKeys
import service.modulediff.ModuleProtocolDiff.modifiedKeys
import service.pipeline.MetadataPipeline
import service.pipeline.PipelineError
import service.pipeline.Print

case class ModuleUpdateRequest(
    moduleId: UUID,
    protocol: ModuleProtocol,
    person: Identity.Person,
    canApproveModule: Boolean,
    versionScheme: VersionScheme
)

@Singleton
final class ModuleDraftService @Inject() (
    val repo: ModuleDraftRepository,
    private val gitBranchService: GitBranchService,
    private val gitCommitService: GitCommitService,
    private val keysToReview: ModuleKeysToReview,
    private val gitFileDownloadService: GitFileService,
    private val pipeline: MetadataPipeline,
    private val reviewService: ModuleReviewService,
    private val gitWebConfig: GitWebConfig,
    private implicit val ctx: ExecutionContext
) extends Logging {

  def getMergeRequestId(module: UUID): Future[Option[MergeRequestId]] = repo.getMergeRequestId(module)

  def getByModuleOpt(moduleId: UUID): Future[Option[ModuleDraft]] = repo.getByModuleOpt(moduleId)

  def checkBranchConsistency(): Future[JsObject] =
    for {
      (drafts, branches) <- repo.getModuleSummaries().zip(gitBranchService.listModuleBranches())
      draftIds         = drafts.iterator.map(_._1).toSet
      branchesByModule = branches.map(branch => UUID.fromString(branch.value) -> branch)
      branchIds        = branchesByModule.iterator.map(_._1).toSet
      orphanedBranches = branchesByModule.filterNot((id, _) => draftIds.contains(id))
      branchesWithoutDraft <- Future.traverse(orphanedBranches) { (id, branch) =>
        gitFileDownloadService
          .downloadModule(id, branch)
          .recover {
            case NonFatal(error) =>
              logger.warn(s"Could not load module metadata from branch ${branch.value}", error)
              None
          }
          .map { module =>
            Json.obj(
              "moduleId"   -> id,
              "title"      -> module.map(_.metadata.title),
              "ects"       -> module.map(_.metadata.ects),
              "branchName" -> branch.value,
              "branchUrl"  -> s"${gitWebConfig.repoUrl}/-/tree/${branch.value}"
            )
          }
      }
    } yield {
      val draftsWithoutBranch = drafts.filterNot((id, _, _) => branchIds.contains(id)).map { (id, title, ects) =>
        Json.obj("moduleId" -> id, "title" -> title, "ects" -> ects)
      }
      Json.obj(
        "isConsistent"         -> (branchesWithoutDraft.isEmpty && draftsWithoutBranch.isEmpty),
        "checkedAt"            -> Instant.now().toString,
        "moduleDraftCount"     -> drafts.size,
        "moduleBranchCount"    -> branches.size,
        "branchesWithoutDraft" -> branchesWithoutDraft,
        "draftsWithoutBranch"  -> draftsWithoutBranch
      )
    }

  def createNew(
      protocol: ModuleProtocol,
      person: Identity.Person,
      versionScheme: VersionScheme
  ): Future[Either[PipelineError, ModuleDraft]] = {
    given CorrelationId = CorrelationId.random()
    val moduleId        = UUID.randomUUID()
    prepare(protocol, versionScheme, moduleId)
      .semiflatMap { prepared =>
        val keys = modifiedKeys(None, prepared._2)
        if keys.isEmpty then Future.failed(new Exception("no changes to the module could be found"))
        else create(prepared, ModuleDraftSource.Added, moduleId, person, keys)
      }
      .value
      .andThen {
        case Success(Right(d)) =>
          logger.infoC(s"module draft created module=${d.module} title=${d.moduleTitle} actor=${person.id}")
        case Failure(e) =>
          logger.errorC(s"module draft create failed actor=${person.id}", e)
        case _ => ()
      }
  }

  def delete(moduleId: UUID): Future[Unit] = {
    given CorrelationId = CorrelationId.random()
    val action          = for {
      _ <- gitBranchService.deleteModuleBranch(moduleId)
      _ <- repo.delete(moduleId).map(_ => ())
    } yield logger.infoC(s"module draft deleted module=$moduleId")
    action.andThen {
      case Failure(e) =>
        logger.errorC(s"module draft delete failed module=$moduleId", e)
      case _ => ()
    }
  }

  def createOrUpdate(request: ModuleUpdateRequest): Future[Either[PipelineError, Unit]] =
    repo
      .hasModuleDraft(request.moduleId)
      .flatMap { hasDraft =>
        given CorrelationId = CorrelationId.random()
        val (label, action) =
          if hasDraft then ("updated", update(request))
          else ("created_from_existing", createFromExistingModule(request))
        action
          .map(_.map { _ =>
            logger.infoC(
              s"module draft $label module=${request.moduleId} title=${request.protocol.metadata.title} actor=${request.person.id}"
            )
          })
          .andThen {
            case Failure(e) =>
              logger.errorC(
                s"module draft create or update failed module=${request.moduleId} actor=${request.person.id}",
                e
              )
            case _ => ()
          }
      }

  private def getFromStaging(id: UUID) = gitFileDownloadService.downloadModuleFromPreviewBranch(id)

  private def createFromExistingModule(request: ModuleUpdateRequest): Future[Either[PipelineError, Unit]] =
    originFor(ModuleDraftSource.Modified, request.moduleId).flatMap { origin =>
      prepare(request.protocol, request.versionScheme, request.moduleId).semiflatMap { prepared =>
        val keys = modifiedKeys(origin, prepared._2)
        if keys.isEmpty then Future.unit
        else create(prepared, ModuleDraftSource.Modified, request.moduleId, request.person, keys).map(_ => ())
      }.value
    }

  /**
   * Commits the update if it changes the module, compared to the canonical form of the last committed print, so that
   * neither format-only differences nor prints of older printers and formatters cause a commit. Without a change, only
   * stale keys of drafts without merge request are repaired. A draft whose changes were reverted entirely is discarded.
   */
  private def update(request: ModuleUpdateRequest): Future[Either[PipelineError, Unit]] =
    for {
      draft <- repo
        .getByModule(request.moduleId)
        .continueIf(draft => canEdit(draft.state(), request.canApproveModule), "can't edit module")
      origin <- originFor(draft.source, draft.module)
      res    <- prepare(request.protocol.copy(id = draft.protocol().id), request.versionScheme, draft.module).flatMapF {
        (print, updated) =>
          val keys = modifiedKeys(origin, updated)
          if keys.isEmpty then discard(draft)
          else
            val changed =
              if print == draft.print then Future.successful(Set.empty[String])
              else readPrint(draft.print, draft.module).toFuture.map(changedKeys(_, updated))
            changed
              .flatMap { changed =>
                if changed.nonEmpty then
                  for {
                    commitId <- gitCommitService.commit(
                      draft.branch,
                      request.person,
                      commitMessage(changed),
                      draft.module,
                      print
                    )
                    _ <- repo.updateDraft(
                      draft.module,
                      updated.metadata.title,
                      updated.metadata.abbrev,
                      Json.toJson(updated),
                      print,
                      keysToBeReviewed(keys),
                      keys,
                      commitId
                    )
                  } yield ()
                else if draft.mergeRequest.isEmpty &&
                  (keys != draft.modifiedKeys || keysToBeReviewed(keys) != draft.keysToBeReviewed)
                then repo.updateKeys(draft.module, keysToBeReviewed(keys), keys)
                else Future.unit
              }
              .map(Right(_))
      }.value
    } yield res

  /**
   * Requires explicit deletion for drafts with a merge request to preserve their review history.
   * Reviews of earlier rounds may still reference a draft after its merge request has been cleared.
   */
  private def discard(draft: ModuleDraft): Future[Either[PipelineError, Unit]] =
    if draft.mergeRequest.isDefined then
      val message =
        "This draft has a merge request and no changes left. Delete the draft explicitly to discard its review."
      Future.successful(Left(PipelineError.validator(List(message), Some(draft.module))))
    else reviewService.delete(draft.module).flatMap(_ => delete(draft.module)).map(Right(_))

  /**
   * Prints, formats, parses and validates `protocol`. The returned protocol is mapped from the validated module, so it
   * reflects formatting like a module downloaded from Git, and keeps the ID of `protocol`.
   */
  private def prepare(
      protocol: ModuleProtocol,
      versionScheme: VersionScheme,
      moduleId: UUID
  ): EitherT[Future, PipelineError, (Print, ModuleProtocol)] =
    EitherT(pipeline.printParseValidate(protocol, versionScheme, moduleId))
      .map((module, print) => (print, module.toProtocol.copy(id = protocol.id)))

  /**
   * Parses a committed `print` with [[RawModuleParser]] like a module downloaded from Git, so that prints of older
   * printers and formatters are compared in their canonical form.
   */
  private def readPrint(print: Print, id: UUID): Either[PipelineError, ModuleProtocol] =
    RawModuleParser.parser.parse(print.value)._1.left.map(PipelineError.parser(_, Some(id)))

  /**
   * The published module a draft of `source` is compared against. Added drafts have none and skip the download. For
   * modified drafts it is required, because an absent origin would classify every non-empty key as modified.
   */
  private def originFor(source: ModuleDraftSource, moduleId: UUID): Future[Option[ModuleProtocol]] =
    if source.isAdded then Future.successful(None)
    else getFromStaging(moduleId).continueIf(_.isDefined, s"module $moduleId does not exist on preview")

  private def commitMessage(updatedKeys: Set[String]) = s"updated keys: ${updatedKeys.mkString(", ")}"

  private def create(
      prepared: (Print, ModuleProtocol),
      source: ModuleDraftSource,
      moduleId: UUID,
      person: Identity.Person,
      keys: Set[String]
  ): Future[ModuleDraft] = {
    val (print, protocol) = prepared
    for {
      branch   <- gitBranchService.createModuleBranch(moduleId)
      commitId <- gitCommitService.commit(
        branch,
        person,
        if source.isAdded then "new module" else commitMessage(keys),
        moduleId,
        print
      )
      created <- repo.create(
        ModuleDraft(
          moduleId,
          protocol.metadata.title,
          protocol.metadata.abbrev,
          person.id,
          branch,
          source,
          Json.toJson(protocol),
          print,
          keysToBeReviewed(keys),
          keys,
          Some(commitId),
          None,
          LocalDateTime.now()
        )
      )
    } yield created
  }

  private def keysToBeReviewed(updatedKeys: Set[String]): Set[String] = updatedKeys.filter(keysToReview.contains)

  private def canEdit(state: ModuleDraftState, canApproveModule: Boolean): Boolean = {
    val canEditByState = state match {
      case ModuleDraftState.Published | ModuleDraftState.ValidForReview | ModuleDraftState.ValidForPublication |
          ModuleDraftState.WaitingForChanges =>
        true
      case ModuleDraftState.WaitingForReview | ModuleDraftState.Unknown | ModuleDraftState.WaitingForPublication =>
        false
    }
    canEditByState || (state == ModuleDraftState.WaitingForReview && canApproveModule)
  }

}
