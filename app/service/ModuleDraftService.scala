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
import git.Branch
import git.CommitId
import git.GitWebConfig
import git.MergeRequestId
import logging.errorC
import logging.failureC
import logging.infoC
import logging.warnC
import logging.CorrelationId
import models.*
import models.core.Identity
import ops.continueIf
import parser.ParsingError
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
    val fields          = s"module=$moduleId actor=${person.id}"
    prepare(protocol, versionScheme, moduleId)
      .semiflatMap { prepared =>
        val keys = modifiedKeys(None, prepared._2)
        if keys.isEmpty then Future.failed(new Exception("no changes to the module could be found"))
        else create(prepared, ModuleDraftSource.Added, moduleId, person, keys)
      }
      .value
      .andThen {
        case Success(res) =>
          val outcome = res.fold(DraftOutcome.rejected, DraftOutcome.Created(_))
          logger.infoC(s"module draft op=create ${outcome.fields} $fields")
        case Failure(e) => logger.failureC(s"module draft create failed $fields", e)
      }
  }

  def delete(moduleId: UUID)(using correlationId: CorrelationId = CorrelationId.random()): Future[Unit] = {
    val branch = Branch(moduleId.toString)
    val action = for {
      _ <- gitBranchService.deleteModuleBranch(moduleId)
      _ <- partial(moduleId, branch, "branch_deletion", "db", None)(repo.delete(moduleId))
    } yield logger.infoC(s"module draft deleted module=$moduleId")
    action.andThen {
      case Failure(e) => logger.failureC(s"module draft delete failed module=$moduleId", e)
      case _          => ()
    }
  }

  def createOrUpdate(request: ModuleUpdateRequest): Future[Either[PipelineError, Unit]] = {
    given CorrelationId = CorrelationId.random()
    val fields          = s"module=${request.moduleId} actor=${request.person.id}"
    repo
      .hasModuleDraft(request.moduleId)
      .flatMap { hasDraft =>
        if hasDraft then update(request).map("update" -> _)
        else createFromExistingModule(request).map("create_from_existing" -> _)
      }
      .andThen {
        case Success((op, outcome)) => logger.infoC(s"module draft op=$op ${outcome.fields} $fields")
        case Failure(e)             => logger.failureC(s"module draft create or update failed $fields", e)
      }
      .map {
        case (_, DraftOutcome.Rejected(error, _)) => Left(error)
        case _                                    => Right(())
      }
  }

  private def getFromStaging(id: UUID) = gitFileDownloadService.downloadModuleFromPreviewBranch(id)

  private def createFromExistingModule(request: ModuleUpdateRequest)(using CorrelationId): Future[DraftOutcome] =
    for {
      origin   <- originFor(ModuleDraftSource.Modified, request.moduleId)
      prepared <- prepare(request.protocol, request.versionScheme, request.moduleId).value
      outcome  <- prepared.fold(
        e => Future.successful(DraftOutcome.rejected(e)),
        prepared => {
          val keys = modifiedKeys(origin, prepared._2)
          if keys.isEmpty then Future.successful(DraftOutcome.Noop)
          else
            create(prepared, ModuleDraftSource.Modified, request.moduleId, request.person, keys).map(
              DraftOutcome.Created(_)
            )
        }
      )
    } yield outcome

  /**
   * Commits the update if it changes the module, compared to the canonical form of the last committed print, so that
   * neither format-only differences nor prints of older printers and formatters cause a commit. Without a change, only
   * stale keys of drafts without merge request are repaired. A draft whose changes were reverted entirely is discarded.
   */
  private def update(request: ModuleUpdateRequest)(using CorrelationId): Future[DraftOutcome] =
    for {
      draft <- repo
        .getByModule(request.moduleId)
        .continueIf(draft => canEdit(draft.state(), request.canApproveModule), "can't edit module")
      origin   <- originFor(draft.source, draft.module)
      prepared <- prepare(request.protocol.copy(id = draft.protocol().id), request.versionScheme, draft.module).value
      outcome  <- prepared.fold(
        e => Future.successful(DraftOutcome.rejected(e)),
        (print, updated) => {
          val keys = modifiedKeys(origin, updated)
          if keys.isEmpty then discard(draft)
          else
            val changed =
              if print == draft.print then Future.successful(Set.empty[String])
              else readPrint(draft).map(changedKeys(_, updated))
            changed.flatMap { changed =>
              if changed.nonEmpty then
                val next = draft.copy(
                  moduleTitle = updated.metadata.title,
                  moduleAbbrev = updated.metadata.abbrev,
                  moduleJson = Json.toJson(updated),
                  print = print,
                  keysToBeReviewed = keysToBeReviewed(keys),
                  modifiedKeys = keys
                )
                commitUpdate(next, request.person, changed)
              else if draft.mergeRequest.isEmpty &&
                (keys != draft.modifiedKeys || keysToBeReviewed(keys) != draft.keysToBeReviewed)
              then repo.updateKeys(draft.module, keysToBeReviewed(keys), keys).map(_ => DraftOutcome.KeysRepaired)
              else Future.successful(DraftOutcome.Noop)
            }
        }
      )
    } yield outcome

  /** Commits the print of the updated `draft` with the `changed` keys and stores the draft with the new commit. */
  private def commitUpdate(draft: ModuleDraft, person: Identity.Person, changed: Set[String])(
      using CorrelationId
  ): Future[DraftOutcome] =
    for {
      sha <- gitCommitService.commit(draft.branch, person, commitMessage(changed), draft.module, draft.print)
      _   <- partial(draft.module, draft.branch, "commit", "db", Some(sha))(
        repo.updateDraft(
          draft.module,
          draft.moduleTitle,
          draft.moduleAbbrev,
          draft.moduleJson,
          draft.print,
          draft.keysToBeReviewed,
          draft.modifiedKeys,
          sha
        )
      )
    } yield DraftOutcome.Committed(draft.branch, sha, changed)

  /**
   * Requires explicit deletion for drafts with a merge request to preserve their review history.
   * Reviews of earlier rounds may still reference a draft after its merge request has been cleared.
   */
  private def discard(draft: ModuleDraft)(using CorrelationId): Future[DraftOutcome] =
    if draft.mergeRequest.isDefined then
      val message =
        "This draft has a merge request and no changes left. Delete the draft explicitly to discard its review."
      Future.successful(
        DraftOutcome.Rejected(PipelineError.validator(List(message), Some(draft.module)), "revert_with_mr")
      )
    else reviewService.delete(draft.module).flatMap(_ => delete(draft.module)).map(_ => DraftOutcome.Discarded)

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
   * Parses the committed print of `draft` with [[RawModuleParser]] like a module downloaded from Git, so that prints of
   * older printers and formatters are compared in their canonical form. A failure omits the parser's found input,
   * which contains module content.
   */
  private def readPrint(draft: ModuleDraft)(using CorrelationId): Future[ModuleProtocol] =
    RawModuleParser.parser.parse(draft.print.value)._1 match {
      case Right(protocol) => Future.successful(protocol)
      case Left(_)         =>
        logger.errorC(
          s"module draft update failed reason=previous_print_unreadable module=${draft.module} lastCommit=${draft.lastCommit.fold("-")(_.value)}"
        )
        Future.failed(
          PipelineError.parser(ParsingError("a readable committed module", "<omitted>"), Some(draft.module))
        )
    }

  /**
   * The published module a draft of `source` is compared against. Added drafts have none and skip the download. For
   * modified drafts it is required, because an absent origin would classify every non-empty key as modified.
   */
  private def originFor(source: ModuleDraftSource, moduleId: UUID)(
      using CorrelationId
  ): Future[Option[ModuleProtocol]] =
    if source.isAdded then Future.successful(None)
    else
      getFromStaging(moduleId)
        .andThen {
          case Success(None) => logger.warnC(s"module draft origin missing reason=origin_missing module=$moduleId")
        }
        .continueIf(_.isDefined, s"module $moduleId does not exist on preview")

  private def commitMessage(updatedKeys: Set[String]) = s"updated keys: ${updatedKeys.mkString(", ")}"

  /**
   * Logs a failure of `next`, which runs after the durable step `completed` succeeded, so that Git and the database may
   * be inconsistent. The failure itself is logged by the enclosing operation.
   */
  private def partial[A](module: UUID, branch: Branch, completed: String, failed: String, sha: Option[CommitId])(
      next: Future[A]
  )(using CorrelationId): Future[A] =
    next.andThen {
      case Failure(e) =>
        logger.errorC(
          s"module draft partial failure outcome=partial module=$module branch=${branch.value} completed=$completed failed=$failed sha=${sha.fold("-")(_.value)} cause=${e.getClass.getName}"
        )
    }

  private def create(
      prepared: (Print, ModuleProtocol),
      source: ModuleDraftSource,
      moduleId: UUID,
      person: Identity.Person,
      keys: Set[String]
  )(using CorrelationId): Future[ModuleDraft] = {
    val (print, protocol) = prepared
    for {
      branch   <- gitBranchService.createModuleBranch(moduleId)
      commitId <- partial(moduleId, branch, "branch", "commit", None)(
        gitCommitService.commit(
          branch,
          person,
          if source.isAdded then "new module" else commitMessage(keys),
          moduleId,
          print
        )
      )
      created <- partial(moduleId, branch, "commit", "db", Some(commitId))(
        repo.create(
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

/** Outcome of a successful draft operation, logged as one summary line without titles, prints or error messages. */
private enum DraftOutcome {
  case Created(draft: ModuleDraft)
  case Committed(branch: Branch, sha: CommitId, keys: Set[String])
  case Noop, KeysRepaired, Discarded
  case Rejected(error: PipelineError, reason: String)

  def fields: String =
    this match {
      case Created(d) =>
        s"outcome=created source=${d.source} branch=${d.branch.value} sha=${d.lastCommit.fold("-")(_.value)} keys=${DraftOutcome.keys(d.modifiedKeys)}"
      case Committed(branch, sha, keys) =>
        s"outcome=committed branch=${branch.value} sha=${sha.value} keys=${DraftOutcome.keys(keys)}"
      case Noop             => "outcome=noop"
      case KeysRepaired     => "outcome=keys_repaired"
      case Discarded        => "outcome=discarded"
      case Rejected(_, why) => s"outcome=rejected reason=$why"
    }
}

private object DraftOutcome {
  private val MaxKeys = 20

  def rejected(error: PipelineError): DraftOutcome =
    Rejected(
      error,
      error match {
        case _: PipelineError.Parser    => "parsing"
        case _: PipelineError.Printer   => "printing"
        case _: PipelineError.Validator => "validation"
      }
    )

  /** Sorted keys, of which at most [[MaxKeys]] are listed. */
  def keys(keys: Set[String]): String = {
    val sorted = keys.toSeq.sorted
    (sorted.take(MaxKeys) ++ Option.when(sorted.size > MaxKeys)(s"+${sorted.size - MaxKeys}")).mkString(",")
  }
}
