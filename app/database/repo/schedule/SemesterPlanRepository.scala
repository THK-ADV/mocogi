package database.repo.schedule

import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import database.table.schedule.SemesterPhasesTable
import database.table.schedule.SemesterPlanTable
import models.schedule.SemesterPhases
import models.schedule.SemesterPlan
import models.schedule.SemesterPlanType
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import slick.jdbc.JdbcProfile

@Singleton
final class SemesterPlanRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider,
    implicit val ctx: ExecutionContext
) extends HasDatabaseConfigProvider[JdbcProfile] {
  import profile.api.*

  private val entries = TableQuery[SemesterPlanTable]
  private val phases  = TableQuery[SemesterPhasesTable]

  /** Entries starting in `[from, to)`, ordered by start. */
  def all(from: LocalDate, to: LocalDate): Future[Seq[SemesterPlan]] =
    db.run(entries.filter(e => e.start >= from && e.start < to).sortBy(e => (e.start, e.end, e.id)).result)

  def create(start: LocalDate, end: LocalDate, kind: SemesterPlanType, label: Option[String]): Future[SemesterPlan] = {
    val entry = SemesterPlan(UUID.randomUUID(), start, end, kind, label)
    db.run(entries += entry).map(_ => entry)
  }

  def update(
      id: UUID,
      start: LocalDate,
      end: LocalDate,
      kind: SemesterPlanType,
      label: Option[String]
  ): Future[Option[SemesterPlan]] = {
    val entry = SemesterPlan(id, start, end, kind, label)
    db.run(entries.filter(_.id === id).update(entry)).map(n => Option.when(n > 0)(entry))
  }

  def delete(id: UUID): Future[Boolean] =
    db.run(entries.filter(_.id === id).delete).map(_ > 0)

  def allPhases(): Future[Seq[SemesterPhases]] =
    db.run(phases.sortBy(_.firstHalfStart).result)

  def upsertPhases(p: SemesterPhases): Future[Unit] =
    db.run(phases.insertOrUpdate(p)).map(_ => ())

  def deletePhases(semester: String): Future[Boolean] =
    db.run(phases.filter(_.semester === semester).delete).map(_ > 0)
}
