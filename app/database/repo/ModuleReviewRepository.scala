package database.repo

import java.time.LocalDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import database.repo.core.StudyProgramPersonRepository
import database.repo.ModuleReviewRepository.PendingModuleReview
import database.table.core.IdentityTable
import database.table.core.StudyProgramPersonTable
import database.table.core.StudyProgramTable
import database.table.ModuleDraftTable
import database.table.ModuleReviewTable
import models.*
import models.core.IDLabel
import models.core.Identity
import models.ModuleReviewStatus.Rejected
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import slick.jdbc.JdbcProfile

@Singleton
final class ModuleReviewRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider,
    studyProgramPersonRepository: StudyProgramPersonRepository,
    implicit val ctx: ExecutionContext
) extends HasDatabaseConfigProvider[JdbcProfile] {

  import database.table.mergeRequestStatusColumnType
  import database.table.moduleReviewStatusColumnType
  import database.table.universityRoleColumnType
  import profile.api.*

  private val tableQuery = TableQuery[ModuleReviewTable]

  def delete(moduleId: UUID): Future[Int] = db.run(tableQuery.filter(_.moduleDraft === moduleId).delete)

  def moduleId(ids: List[UUID]): Future[UUID] =
    db.run(tableQuery.filter(_.id.inSet(ids)).map(_.moduleDraft).distinct.result.single)

  def getStatusByModule(moduleId: UUID): Future[Seq[ModuleReviewStatus]] =
    db.run(tableQuery.filter(_.moduleDraft === moduleId).map(_.status).result)

  /**
   * Stores the decision for all reviews, or fails without changes if one of them has the opposite decision. Repeating
   * a decision is allowed, so that a failed update of the merge request can be retried.
   */
  def update(ids: List[UUID], status: ModuleReviewStatus, comment: Option[String], person: String): Future[Unit] = {
    val update = tableQuery
      .filter(r => r.id.inSet(ids) && (r.isPending || r.status === status))
      .map(a => (a.status, a.comment, a.respondedBy, a.respondedAt))
      .update((status, comment, Some(person), Some(LocalDateTime.now)))
      .flatMap { updated =>
        if updated == ids.distinct.size then DBIO.successful(())
        else DBIO.failed(new Exception(s"reviews ($ids) can not be ${status.id}, some are missing or already decided"))
      }
    db.run(update.transactionally)
  }

  def getAtomicByModule(moduleId: UUID): Future[Seq[ModuleReview.Atomic]] =
    db.run(
      tableQuery
        .filter(_.moduleDraft === moduleId)
        .join(TableQuery[StudyProgramTable])
        .on(_.studyProgram === _.id)
        .joinLeft(TableQuery[IdentityTable])
        .on(_._1.respondedBy === _.id)
        .result
        .map(_.map {
          case ((r, sp), p) =>
            r.copy(
              studyProgram = IDLabel(sp.id, sp.deLabel, sp.enLabel),
              respondedBy = p.collect { case p if p.isPerson => Identity.toPersonUnsafe(p) }
            )
        })
    )

  def getAllPending(): Future[Seq[PendingModuleReview]] = {
    val directed = for {
      review     <- tableQuery
      assignment <- TableQuery[StudyProgramPersonTable]
      if assignment.studyProgram === review.studyProgram && assignment.role === review.role
      director <- assignment.personFk if director.isPerson && director.isActive
    } yield (review, director)

    /** Only rejections with an active director suppress reminders for the other reviews of a draft. */
    val rejected = directed.filter(_._1.status === (Rejected: ModuleReviewStatus))
    val query    = for {
      (review, director) <- directed
      if review.isPending && !rejected.filter(_._1.moduleDraft === review.moduleDraft).exists
      program <- TableQuery[StudyProgramTable] if program.id === review.studyProgram
      degree  <- program.degreeFk
      draft   <- TableQuery[ModuleDraftTable] if draft.module === review.moduleDraft
      author  <- draft.authorFk if author.isPerson
    } yield (
      program.deLabel,
      degree.deLabel,
      (draft.module, draft.moduleTitle, draft.moduleAbbrev),
      (author.id, author.firstname, author.lastname, author.campusId),
      (director.id, director.firstname, director.lastname, director.campusId)
    )
    db.run(query.result)
      .map(_.map { (program, degree, module, author, director) =>
        PendingModuleReview(
          program,
          degree,
          ModuleCore.apply.tupled(module),
          PersonCore.apply.tupled(author),
          PersonCore.apply.tupled(director)
        )
      })
  }

  private def getAllReviews0(person: Option[String]) = {
    val spp      = studyProgramPersonRepository.directorsQuery(person)
    val eligible = tableQuery
      .join(spp)
      .on((r, s) => r.studyProgram === s._1.studyProgram && r.role === s._1.role)
      .map(_._1.moduleDraft)
    val query = tableQuery
      .filter(_.moduleDraft.in(eligible))
      .joinLeft(spp)
      .on((r, spp) => r.studyProgram === spp._1.studyProgram && r.role === spp._1.role)
      .join(TableQuery[ModuleDraftTable])
      .on(_._1.moduleDraft === _.module)
      .flatMap(a => a._2.authorFk.filter(_.isPerson).map(a -> _))
      .map {
        case (((r, spp), d), p) =>
          (
            d.module,
            d.moduleTitle,
            d.moduleAbbrev,
            p,
            r.role,
            r.studyProgram,
            r.status,
            spp.map(s => (s._2.id, s._2.deLabel, s._2.enLabel, s._3)),
            r.id,
            d.mergeRequestStatus
          )
      }
      .distinctOn(a => (a._1, a._4, a._5, a._6))
    db.run(query.result)
  }

  def getAllReviews() = getAllReviews0(None)

  def getAllReviewsForUser(person: String) = getAllReviews0(Some(person))

  /** Whether the person is responsible for all reviews, and none of them has a decision other than `status`. */
  def canDecide(reviewIds: List[UUID], person: String, status: ModuleReviewStatus): Future[Boolean] =
    db.run(
      tableQuery
        .filter(r => r.id.inSet(reviewIds) && (r.isPending || r.status === status) && isDirector(r, person))
        .size
        .result
        .map(_ == reviewIds.size)
    )

  def canApproveModule(moduleId: UUID, person: String): Future[Boolean] =
    db.run(tableQuery.filter(r => r.moduleDraft === moduleId && isDirector(r, person)).exists.result)

  /** Whether the person holds the role of the review in its study program. */
  private def isDirector(review: ModuleReviewTable, person: String): Rep[Boolean] =
    TableQuery[StudyProgramPersonTable]
      .filter(p => p.person === person && p.studyProgram === review.studyProgram && p.role === review.role)
      .exists

  def replace(module: UUID, reviews: Seq[ModuleReview.DB]): Future[Unit] =
    db.run(
      DBIO
        .seq(
          TableQuery[ModuleDraftTable].filter(_.module === module).map(_.module).forUpdate.result,
          tableQuery.filter(_.moduleDraft === module).delete,
          tableQuery ++= reviews
        )
        .transactionally
    )
}

object ModuleReviewRepository {
  case class PendingModuleReview(
      reviewStudyProgramLabel: String,
      reviewDegreeLabel: String,
      module: ModuleCore,
      moduleAuthor: PersonCore,
      director: PersonCore
  )
}
