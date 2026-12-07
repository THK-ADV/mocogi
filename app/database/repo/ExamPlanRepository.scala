package database.repo

import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Random

import database.table.core.AssessmentMethodTable
import database.table.core.IdentityTable
import database.table.core.RoomTable
import database.table.ExamEntryDraftTable
import database.table.ExamPlanTable
import models.*
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import play.api.libs.json.JsValue
import play.api.libs.json.Json
import slick.jdbc.GetResult
import slick.jdbc.JdbcProfile

/**
 * Exam plans, their appointments and the published copies. Writes lock the plan row, which serializes them with
 * publication and closing, and fail with a [[ExamPlanRepository.ConflictException]] on a closed plan. Unlike schedule
 * plans, exam plans stay editable after publication until they are closed.
 */
@Singleton
final class ExamPlanRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider,
    implicit val ctx: ExecutionContext
) extends HasDatabaseConfigProvider[JdbcProfile] {
  import database.MyPostgresProfile.MyAPI.getJson
  import database.MyPostgresProfile.MyAPI.setJson
  import database.MyPostgresProfile.MyAPI.setStringArray
  import database.MyPostgresProfile.MyAPI.setUUIDArray
  import database.MyPostgresProfile.MyAPI.setUUIDArrayOption
  import database.MyPostgresProfile.MyAPI.PgArrayPositionedResult
  import profile.api.*

  private val plans       = TableQuery[ExamPlanTable]
  private val entryDrafts = TableQuery[ExamEntryDraftTable]

  /** Exam plans sorted chronologically by semester and then by phase, optionally only those of the semester. */
  def all(semester: Option[String]): Future[Seq[ExamPlan]] =
    db.run(
      plans
        .filterOpt(semester)(_.semester === _)
        .sortBy(p => (p.semester.substring(5), p.semester, p.phase))
        .result
    )

  /** The exam plan with its semester and whether it differs from its published copies. */
  def get(id: UUID): Future[Option[(ExamPlan, Semester, Boolean)]] =
    db.run(
      plans.filter(_.id === id).result.headOption.flatMap {
        case Some(plan) => hasUnpublishedChanges(id).map(c => Some((plan, Semester(plan.semester), c)))
        case None       => DBIO.successful(None)
      }
    )

  /** Creates the exam plan of the semester and phase, failing if it already exists, even if created concurrently. */
  def create(p: ExamPlanProtocol): Future[ExamPlan] = {
    val now  = LocalDateTime.now()
    val plan = ExamPlan(UUID.randomUUID(), p.semester, p.phase, now, now, None, None)
    val at   = Timestamp.valueOf(now)
    run(ExamPlanProtocol.validate(p)) {
      sqlu"""INSERT INTO exams.exam_plan (id, semester, phase, created_at, updated_at)
             VALUES (${plan.id.toString}::uuid, ${p.semester}, ${p.phase}, $at, $at)
             ON CONFLICT (semester, phase) DO NOTHING""".flatMap(inserted =>
        if inserted == 1 then DBIO.successful(plan)
        else DBIO.failed(IllegalArgumentException("exam plan already exists for semester and phase"))
      )
    }
  }

  /** Deletes the exam plan with its appointments unless it was ever published. */
  def delete(id: UUID): Future[Unit] = {
    val query = examPlan(id, lock = true).flatMap(plan =>
      if plan.publishedAt.nonEmpty then conflict("a published exam plan cannot be deleted")
      else plans.filter(_.id === id).delete.map(_ => ())
    )
    db.run(query.transactionally)
  }

  /** Planning pool of the exam plan selected by the configuration, see `exams.exam_pool`. */
  def pool(plan: UUID, c: ExamPoolConfig): Future[JsValue] =
    run(ExamPoolConfig.validate(c)) {
      examPlan(plan, lock = false) >> knownMethods(c) >>
        sql"""SELECT exams.exam_pool(${plan.toString}::uuid, ${c.phases}::text[], ${c.assessmentMethods}::text[])"""
          .as[JsValue]
          .head
    }

  /** Shared pool configuration of the exam plan, the default one if none is stored. */
  def poolConfig(plan: UUID): Future[ExamPoolConfig] =
    db.run(examPlan(plan, lock = false).flatMap(storedConfig))

  /**
   * Stores the pool configuration of the exam plan if it changes. The available invigilators must be persons. Existing
   * invigilators are kept.
   */
  def setPoolConfig(planId: UUID, c: ExamPoolConfig): Future[ExamPoolConfig] =
    run(ExamPoolConfig.validate(c)) {
      for {
        plan    <- examPlan(planId, lock = true)
        _       <- knownMethods(c)
        _       <- persons("available invigilators must be persons", c.availableInvigilators)
        current <- storedConfig(plan)
        _       <-
          if current == c then DBIO.successful(0)
          else sqlu"""INSERT INTO exams.exam_pool_config (plan, config)
                    VALUES (${planId.toString}::uuid, ${Json.toJson(c)})
                    ON CONFLICT (plan) DO UPDATE SET config = excluded.config"""
      } yield c
    }

  /** Appointments of the exam plan, optionally only those overlapping the interval. */
  def drafts(plan: UUID, interval: Option[(Instant, Instant)]): Future[JsValue] =
    db.run(examPlan(plan, lock = false) >> entries(Some(plan), None, None, interval))

  /** Published appointments of the semester and/or overlapping the interval, without the planning figures. */
  def published(semester: Option[String], interval: Option[(Instant, Instant)]): Future[JsValue] =
    db.run(entries(None, semester, None, interval))

  /**
   * Page of the published appointments with the publication times of their exam plans as JSON text, passed through
   * unparsed, see `exams.get_invigilations`.
   */
  def invigilations(person: Option[String], past: Boolean, limit: Option[Int], offset: Int): Future[String] =
    db.run(sql"SELECT exams.get_invigilations($person, $past, $limit, $offset)".as[String].head)

  /**
   * Creates appointments of existing exams. The exams are locked against merges and deletions, which would otherwise
   * fail the insert on the foreign key.
   *
   * @return the created appointments
   */
  def createEntries(plan: UUID, requests: List[ExamEntryCreate]): Future[JsValue] = {
    val ids   = requests.map(_ => UUID.randomUUID())
    val exams = requests.map(_.exam).distinct
    run {
      require(requests.nonEmpty, "at least one exam entry is required")
      requests.foreach(r => ExamEntryUpdate.validate(r.start, r.end, r.expectedParticipants))
    } {
      for {
        _     <- examPlan(plan, lock = true)
        known <- sql"SELECT id::text FROM exams.exam WHERE id = ANY ($exams) ORDER BY id FOR KEY SHARE"
          .as[String]
          .map(_.map(UUID.fromString))
        _ <- missing("unknown exams", exams.filterNot(known.toSet))
        _ <- knownAssessmentMethods(requests.map(_.assessmentMethod))
        _ <- entryDrafts ++= ids
          .zip(requests)
          .map((id, r) => (id, plan, r.exam, r.start, r.end, r.expectedParticipants, Some(r.assessmentMethod)))
        _    <- touch(plan)
        json <- entries(Some(plan), None, Some(ids), None)
      } yield json
    }
  }

  /** Replaces times, expected participants and assessment method if they change, keeping the rooms. */
  def updateEntry(plan: UUID, entry: UUID, u: ExamEntryUpdate): Future[JsValue] = {
    val fields = entryOf(plan, entry).map(e => (e.start, e.end, e.expectedParticipants, e.assessmentMethod))
    val values = (u.start, u.end, u.expectedParticipants, u.assessmentMethod)
    run(ExamEntryUpdate.validate(u.start, u.end, u.expectedParticipants)) {
      for {
        _       <- examPlan(plan, lock = true)
        current <- fields.result.headOption.flatMap {
          case Some(current) => DBIO.successful(current)
          case None          => DBIO.failed(new NoSuchElementException("exam entry not found"))
        }
        _ <-
          if u.assessmentMethod.isDefined || current._4.isEmpty then DBIO.unit
          else DBIO.failed(new IllegalArgumentException("assessmentMethod must not be cleared"))
        _    <- knownAssessmentMethods(u.assessmentMethod.toList)
        _    <- if current == values then DBIO.unit else fields.update(values) >> touch(plan)
        json <- single(plan, entry)
      } yield json
    }
  }

  /**
   * Replaces the room allocations of the appointment. Invigilators are stored as a sorted set of person ids, which must
   * not exceed a known `requiredInvigilators`. The partition is trimmed and must be given completely or not at all.
   */
  def setRooms(plan: UUID, entry: UUID, rooms: List[ExamRoomAllocation]): Future[JsValue] = {
    val allocations = rooms.map(r =>
      r.copy(
        invigilators = r.invigilators.distinct.sorted,
        partitionBy = r.partitionBy.map(_.trim),
        partitionValue = r.partitionValue.map(_.trim)
      )
    )
    val roomIds      = rooms.map(_.room)
    val invigilators = allocations.flatMap(_.invigilators).distinct
    run {
      require(roomIds.distinct.size == roomIds.size, "a room must be allocated only once")
      require(rooms.forall(_.allocatedSeats.forall(_ >= 0)), "allocatedSeats must not be negative")
      require(rooms.forall(_.requiredInvigilators.forall(_ >= 0)), "requiredInvigilators must not be negative")
      allocations.foreach(a =>
        a.requiredInvigilators.foreach(n =>
          require(
            a.invigilators.size <= n,
            s"room ${a.room} has ${a.invigilators.size} invigilators, but requires only $n"
          )
        )
      )
      require(
        allocations.forall(a =>
          a.partitionBy.isDefined == a.partitionValue.isDefined && (a.partitionBy ++ a.partitionValue)
            .forall(_.nonEmpty)
        ),
        "partitionBy and partitionValue must both be nonblank or both null"
      )
    } {
      for {
        _       <- examPlan(plan, lock = true)
        exists  <- entryOf(plan, entry).exists.result
        _       <- if exists then DBIO.successful(()) else DBIO.failed(new NoSuchElementException("exam entry not found"))
        known   <- TableQuery[RoomTable].filter(_.id.inSet(roomIds)).map(_.id).result
        _       <- missing("unknown rooms", roomIds.filterNot(known.toSet))
        _       <- persons("invigilators must be persons", invigilators)
        changed <- sql"SELECT exams.set_exam_room_drafts(${entry.toString}::uuid, ${Json.toJson(allocations)})"
          .as[Boolean]
          .head
        _    <- if changed then touch(plan) else DBIO.unit
        json <- single(plan, entry)
      } yield json
    }
  }

  /**
   * Fills the open known demand of the selected rooms of the exam plan with active persons of the available
   * invigilators of its pool configuration, see [[InvigilationDuty.assign]]. Writes only the rooms that change.
   *
   * @return
   *   all appointments of the plan
   */
  def assignInvigilators(plan: UUID, selected: Set[InvigilationDutyRef]): Future[JsValue] = {
    val query = for {
      current    <- examPlan(plan, lock = true)
      config     <- storedConfig(current)
      candidates <- TableQuery[IdentityTable]
        .filter(i => i.id.inSet(config.availableInvigilators) && i.isPerson && i.isActive)
        .map(_.id)
        .result
        .map(Random.shuffle(_))
      duties <-
        if candidates.isEmpty then DBIO.successful(Vector.empty)
        else
          sql"""SELECT draft.id::text, draft_room.room::text, draft."start", draft."end", draft_room.required_invigilators, draft_room.invigilators
                   FROM exams.exam_entry_draft draft
                   JOIN exams.exam_room_draft draft_room ON draft_room.exam_entry_draft = draft.id
                   WHERE draft.plan = ${plan.toString}::uuid
                   ORDER BY draft."start", draft.id, draft_room.room""".as[InvigilationDuty]
      changed = InvigilationDuty.assign(duties, candidates, selected)
      _ <-
        if changed.isEmpty then DBIO.unit
        else {
          val assignments =
            Json.toJson(
              changed.map(d => Json.obj("entry" -> d.entry, "room" -> d.room, "invigilators" -> d.invigilators))
            )
          sqlu"""UPDATE exams.exam_room_draft draft_room
                 SET invigilators = assignment.invigilators
                 FROM jsonb_to_recordset($assignments) AS assignment(entry uuid, room uuid, invigilators text[])
                 WHERE draft_room.exam_entry_draft = assignment.entry AND draft_room.room = assignment.room""" >>
            touch(plan)
        }
      json <- entries(Some(plan), None, None, None)
    } yield json
    db.run(query.transactionally)
  }

  /** Deletes the appointment with its rooms and returns `false` if it does not exist. */
  def deleteEntry(plan: UUID, entry: UUID): Future[Boolean] = {
    val query = for {
      _     <- examPlan(plan, lock = true)
      count <- entryOf(plan, entry).delete
      _     <- if count == 1 then touch(plan) else DBIO.successful(0)
    } yield count == 1
    db.run(query.transactionally)
  }

  /** Publishes the exam plan, see `exams.publish_exam_plan`. An empty plan removes its published copies. */
  def publish(plan: UUID): Future[Unit] = {
    val query = examPlan(plan, lock = true) >>
      sql"SELECT exams.publish_exam_plan(${plan.toString}::uuid)".as[Int].head.map(_ => ())
    db.run(query.transactionally)
  }

  /**
   * Closes the exam plan, which is final, unless it has unpublished changes. It takes the
   * [[ExamPlanRepository.closeLock]] exclusively, so that a concurrent merge of exams either completes before or sees
   * the closed plan.
   */
  def close(plan: UUID): Future[Unit] = {
    val query = for {
      _       <- examPlan(plan, lock = true)
      _       <- sql"SELECT pg_advisory_xact_lock(hashtextextended(${ExamPlanRepository.closeLock}, 0))".as[String]
      changes <- hasUnpublishedChanges(plan)
      _       <-
        if changes then conflict("an exam plan with unpublished changes cannot be closed")
        else plans.filter(_.id === plan).map(_.closedAt).update(Some(LocalDateTime.now()))
    } yield ()
    db.run(query.transactionally)
  }

  /** Compares the contents of the exam plan with its published copies. */
  private def hasUnpublishedChanges(plan: UUID): DBIO[Boolean] =
    sql"SELECT exams.exam_plan_has_unpublished_changes(${plan.toString}::uuid)".as[Boolean].head

  /** Runs the validation and then the action in one transaction, failing the future if either throws. */
  private def run[A](validate: => Unit)(action: DBIO[A]): Future[A] =
    Future(validate).flatMap(_ => db.run(action.transactionally))

  private def entryOf(plan: UUID, entry: UUID) =
    entryDrafts.filter(e => e.id === entry && e.plan === plan)

  private def storedConfig(plan: ExamPlan): DBIO[ExamPoolConfig] =
    sql"SELECT config FROM exams.exam_pool_config WHERE plan = ${plan.id.toString}::uuid"
      .as[JsValue]
      .headOption
      .map(_.fold(ExamPoolConfig.default(plan.phase))(_.as[ExamPoolConfig]))

  private def knownMethods(c: ExamPoolConfig): DBIO[Unit] = knownAssessmentMethods(c.assessmentMethods)

  private def knownAssessmentMethods(methods: List[String]): DBIO[Unit] =
    TableQuery[AssessmentMethodTable]
      .filter(_.id.inSet(methods))
      .map(_.id)
      .result
      .flatMap(known => missing("unknown assessment methods", methods.filterNot(known.toSet)))

  private def persons(message: String, ids: List[String]): DBIO[Unit] =
    TableQuery[IdentityTable]
      .filter(i => i.id.inSet(ids) && i.isPerson)
      .map(_.id)
      .result
      .flatMap(known => missing(message, ids.filterNot(known.toSet)))

  private given GetResult[InvigilationDuty] =
    r =>
      InvigilationDuty(
        UUID.fromString(r.nextString()),
        UUID.fromString(r.nextString()),
        r.nextTimestamp().toInstant,
        r.nextTimestamp().toInstant,
        r.nextIntOption(),
        r.nextArray[String]().toList
      )

  private def missing(message: String, ids: Seq[Any]): DBIO[Unit] =
    if ids.isEmpty then DBIO.successful(())
    else DBIO.failed(new IllegalArgumentException(s"$message: ${ids.mkString(", ")}"))

  private def conflict(message: String): DBIO[Nothing] = DBIO.failed(ExamPlanRepository.ConflictException(message))

  /** Returns the exam plan. Locking its row for a write fails on a closed plan. */
  private def examPlan(id: UUID, lock: Boolean): DBIO[ExamPlan] = {
    val query = plans.filter(_.id === id)
    (if lock then query.forUpdate else query).result.headOption.flatMap {
      case Some(plan) if lock && plan.closedAt.nonEmpty => conflict("exam plan is closed")
      case Some(plan)                                   => DBIO.successful(plan)
      case None                                         => DBIO.failed(new NoSuchElementException("exam plan not found"))
    }
  }

  private def touch(plan: UUID): DBIO[Int] =
    plans.filter(_.id === plan).map(_.updatedAt).update(LocalDateTime.now())

  /** Appointments matching all defined filters, see `exams.get_exam_entries`. */
  private def entries(
      plan: Option[UUID],
      semester: Option[String],
      ids: Option[List[UUID]],
      interval: Option[(Instant, Instant)]
  ): DBIO[JsValue] = {
    val from = interval.map(i => Timestamp.from(i._1))
    val to   = interval.map(i => Timestamp.from(i._2))
    sql"""SELECT exams.get_exam_entries(${plan.map(_.toString)}::uuid, $semester, $ids::uuid[], $from::timestamptz, $to::timestamptz)"""
      .as[JsValue]
      .head
  }

  private def single(plan: UUID, entry: UUID): DBIO[JsValue] =
    entries(Some(plan), None, Some(List(entry)), None).map(json => (json \ 0).get)
}

object ExamPlanRepository {

  /** A write that conflicts with the state of the exam plan, e.g. on a closed one. */
  final class ConflictException(message: String) extends RuntimeException(message)

  /**
   * Advisory lock key that serializes closing exam plans with merging exams. Locking the exams of a plan instead misses
   * exams that a concurrent merge repoints the plan's appointments to while the lock waits.
   */
  val closeLock = "exams.exam_plan.close"
}
