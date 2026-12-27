package service

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal
import scala.util.Failure

import database.repo.core.StudyProgramDirectorsRepository
import database.repo.core.StudyProgramDirectorsRepository.StudyProgramDirector
import database.repo.ModuleDraftRepository
import database.repo.ModuleReviewRepository
import git.api.GitMergeRequestService
import git.GitRepositoryConfig
import git.GitReviewConfig
import git.MergeRequestId
import git.MergeRequestStatus
import logging.errorC
import logging.failureC
import logging.infoC
import logging.CorrelationId
import models.*
import models.core.IDLabel
import models.core.Identity
import models.ModuleReviewStatus.Approved
import models.ModuleReviewStatus.Pending
import models.ModuleReviewStatus.Rejected
import models.ModuleReviewSummaryStatus.WaitingForChanges
import models.ModuleReviewSummaryStatus.WaitingForReview
import ops.continueIf
import permission.Permissions
import play.api.Logging

@Singleton
final class ModuleReviewService @Inject() (
    private val draftRepo: ModuleDraftRepository,
    private val reviewRepo: ModuleReviewRepository,
    private val directorsRepository: StudyProgramDirectorsRepository,
    private val api: GitMergeRequestService,
    private val repositoryConfig: GitRepositoryConfig,
    private val reviewConfig: GitReviewConfig,
    private val keysToReview: ModuleKeysToReview,
    private implicit val ctx: ExecutionContext
) extends Logging {

  /** Whether the user may approve or reject the reviews, which includes repeating the same decision. */
  def canDecide(reviewIds: List[UUID], person: String, approve: Boolean): Future[Boolean] =
    reviewRepo.canDecide(reviewIds, person, if approve then Approved else Rejected)

  /**
   * Returns true if the person can approve the module.
   * This depends on whether the user is a PAV or has admin permissions
   */
  def canApproveModule(moduleId: UUID, person: String, permissions: Permissions): Future[Boolean] =
    if permissions.isAdmin then Future.successful(true) else reviewRepo.canApproveModule(moduleId, person)

  /** Requests reviews for the affected keys, or automatically approves a draft with no such keys. */
  def create(moduleId: UUID, author: Identity.Person): Future[Unit] =
    openMergeRequest(moduleId, author, bypassReview = false)

  /** The caller must check permission to bypass review. */
  def fastForward(moduleId: UUID, author: Identity.Person): Future[Unit] =
    openMergeRequest(moduleId, author, bypassReview = true)

  /** Reviews of an earlier merge request are deleted, as they must not decide about the new one. */
  private def openMergeRequest(moduleId: UUID, author: Identity.Person, bypassReview: Boolean): Future[Unit] = {
    given CorrelationId = CorrelationId.random()
    val action          = for {
      draft <- draftRepo.getByModule(moduleId).continueIf(d => canRequestReview(d.state()), "can't request a review")
      metadata = draft.protocol().metadata
      keys     = if bypassReview then Set.empty[String] else draft.keysToBeReviewed
      reviewers <-
        if keys.nonEmpty then createReviews(draft, metadata.po) else reviewRepo.delete(draft.module).map(_ => Nil)
      labels =
        if bypassReview then List(reviewConfig.autoApprovedLabel, reviewConfig.reviewBypassLabel)
        else if keys.isEmpty then List(reviewConfig.autoApprovedLabel)
        else List(reviewConfig.reviewRequiredLabel)
      mergeRequest <- api.create(
        draft.branch,
        repositoryConfig.previewBranch,
        s"${author.fullName}: ${metadata.title} (${metadata.abbrev})",
        mrDesc(draft.modifiedKeys, keys, reviewers),
        needsApproval = keys.nonEmpty,
        labels
      )
      _ <- draftRepo.updateMergeRequest(draft.module, Some(mergeRequest))
    } yield {
      val fields = s"module=$moduleId mr=${mergeRequest._1.value} actor=${author.id}"
      if bypassReview then logger.infoC(s"module review fast forwarded $fields")
      else {
        val mode = if keys.isEmpty then "auto_approved" else "review_required"
        logger.infoC(s"module review created $fields mode=$mode")
      }
    }
    action.andThen {
      case Failure(e) =>
        val operation = if bypassReview then "fast forward" else "create"
        logger.errorC(s"module review $operation failed module=$moduleId actor=${author.id}", e)
    }
  }

  /** Deletes the merge request and reviews, then clears the draft's merge request. */
  def delete(moduleId: UUID)(using correlationId: CorrelationId = CorrelationId.random()): Future[Unit] = {
    def go(id: Option[MergeRequestId]) =
      for {
        _ <- id.fold(Future.unit)(api.delete)
        _ <- reviewRepo.delete(moduleId).flatMap(_ => draftRepo.updateMergeRequest(moduleId, None)).andThen {
          case Failure(e) =>
            id.foreach(mr =>
              logger.errorC(
                s"module review partial failure outcome=partial module=$moduleId mr=${mr.value} completed=mr_deletion failed=db cause=${e.getClass.getName}"
              )
            )
        }
      } yield logger.infoC(
        s"module review deleted module=$moduleId mr=${id.map(_.value).getOrElse("none")}"
      )

    draftRepo
      .getByModuleOpt(moduleId)
      .flatMap {
        case Some(draft) => go(draft.mergeRequestId)
        case _           => Future.unit
      }
      .andThen {
        case Failure(e) =>
          logger.failureC(s"module review delete failed module=$moduleId", e)
      }
  }

  /**
   * Closes the merge request on rejection or approves it after the last approval, then comments on it. The decision is
   * stored first, since approving the merge request triggers its merge. If GitLab fails afterwards, the merge request
   * stays open and the same decision can be repeated. A failed comment is only logged.
   */
  def update(ids: List[UUID], reviewer: Identity.Person, approve: Boolean, comment: Option[String]): Future[Unit] = {
    given CorrelationId = CorrelationId.random()
    val newStatus       = if (approve) Approved else Rejected

    def commentBody(summaryStatus: ModuleReviewSummaryStatus) = {
      val body =
        s"""Author: ${reviewer.fullName}
           |
           |Status: ${summaryStatus.enLabel}
           |
           |Action: ${newStatus.enLabel}""".stripMargin
      comment.fold(body)(c => s"$body\n\nComment: $c")
    }

    val action = for {
      moduleId       <- reviewRepo.moduleId(ids)
      mergeRequestId <- draftRepo.getByModuleOpt(moduleId).flatMap { draft =>
        draft.filter(_.state() == ModuleDraftState.WaitingForReview).flatMap(_.mergeRequestId) match {
          case Some(id) => Future.successful(id)
          case None     =>
            Future.failed(
              new Exception(
                "one of the following errors occurred: no module draft found. no merge request id found. status is not waiting for review"
              )
            )
        }
      }
      _       <- reviewRepo.update(ids, newStatus, comment, reviewer.id)
      reviews <- reviewRepo.getStatusByModule(moduleId)
      _       <-
        if !approve then api.close(mergeRequestId).flatMap(draftRepo.updateMergeRequestStatus(moduleId, _))
        else if reviews.forall(_ == Approved) then
          api.approve(mergeRequestId).flatMap(draftRepo.updateMergeRequestStatus(moduleId, _))
        else Future.unit
      _ <- api.comment(mergeRequestId, commentBody(ModuleReviewSummaryStatus(reviews).get)).recover {
        case NonFatal(e) =>
          logger.errorC(s"module review comment failed module=$moduleId mr=${mergeRequestId.value}", e)
      }
    } yield logger.infoC(
      s"module review updated module=$moduleId mr=${mergeRequestId.value} actor=${reviewer.id} approved=$approve reviews=${ids.size}"
    )
    action.andThen {
      case Failure(e) =>
        logger.errorC(
          s"module review update failed actor=${reviewer.id} approved=$approve reviews=${ids.size}",
          e
        )
    }
  }

  def allByModule(moduleId: UUID): Future[Seq[ModuleReview.Atomic]] = reviewRepo.getAtomicByModule(moduleId)

  /**
   * Returns reviews visible to the person, including each module's progress across all its reviews. A decided review can
   * be performed again while its merge request is still open, as updating GitLab failed then.
   */
  def moduleReviews(person: Identity.Person, permissions: Permissions): Future[Iterable[ReviewerApproval]] = {
    val reviews = if permissions.isAdmin then reviewRepo.getAllReviews() else reviewRepo.getAllReviewsForUser(person.id)
    reviews.map(_.groupBy(_._1).flatMap {
      case (_, entries) =>
        val summaryStatus = ModuleReviewSummaryStatus(entries.map(_._7)).get
        entries.collect {
          case (
                moduleId,
                moduleTitle,
                moduleAbbrev,
                author,
                role,
                _,
                status,
                Some((sp, de, en, degree)),
                id,
                mrStatus
              ) =>
            val isOpen    = mrStatus.contains(MergeRequestStatus.Open)
            val canReview = summaryStatus match {
              case WaitingForChanges                  => isOpen && status == Rejected
              case WaitingForReview(approved, needed) => status == Pending || isOpen && approved == needed
            }
            ReviewerApproval(
              id,
              moduleId,
              moduleTitle,
              moduleAbbrev,
              Identity.toPersonUnsafe(author),
              role,
              summaryStatus,
              IDLabel(sp, de, en),
              degree,
              canReview
            )
        }
    })
  }

  private def createReviews(draft: ModuleDraft, po: ModulePOProtocol): Future[Iterable[String]] = {
    val roles: Set[UniversityRole] =
      if draft.keysToBeReviewed.exists(keysToReview.isPAVReview) then Set(UniversityRole.PAV) else Set.empty
    val affected = if po.mandatory.nonEmpty then po.mandatory.map(_.po) else po.optional.map(_.po)
    for {
      directors <- directorsRepository.all(affected.toSet, roles)
      _         <- reviewRepo.delete(draft.module)
      reviews = directors.distinctBy(d => (d.role, d.studyProgramId)).map { d =>
        ModuleReview[String, String](
          UUID.randomUUID(),
          draft.module,
          d.role,
          Pending,
          d.studyProgramId,
          None,
          None,
          None
        )
      }
      _ <- reviewRepo.createMany(reviews)
    } yield directors.groupBy(d => (d.role, d.studyProgramId)).values.map(reviewer)
  }

  private def reviewer(directors: Seq[StudyProgramDirector]): String = {
    val dir   = directors.head
    val names = directors
      .sortBy(_.directorLastname)
      .map(d => s"${d.directorLastname} ${d.directorFirstname.headOption.fold("")(c => s"$c.")}".trim)
      .mkString(", ")
    s"${dir.role.id.toUpperCase} ${dir.studyProgramLabel} ${dir.studyProgramDegreeLabel} ($names)"
  }

  private def mrDesc(
      modifiedKeys: Set[String],
      keysToBeReviewed: Set[String],
      reviewer: Iterable[String]
  ) = {
    def go(as: List[String]): String = as.sorted.iterator.map(a => s"\n- $a").mkString

    if (keysToBeReviewed.isEmpty && reviewer.isEmpty)
      s"""modified keys:
         |${go(modifiedKeys.toList)}""".stripMargin
    else s"""modified keys:
            |${go(modifiedKeys.toList)}
            |
            |keys to be reviewed:
            |${go(keysToBeReviewed.toList)}
            |
            |reviewer:
            |${go(reviewer.toList)}""".stripMargin
  }

  private def canRequestReview(state: ModuleDraftState): Boolean =
    state == ModuleDraftState.ValidForReview || state == ModuleDraftState.ValidForPublication
}
