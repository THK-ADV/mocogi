package database.repo.core

import javax.inject.Inject
import javax.inject.Named
import javax.inject.Provider
import javax.inject.Singleton

import scala.concurrent.duration.*
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal

import auth.CampusId
import database.table.core.*
import models.core.Identity
import models.core.Identity.Person
import models.EmploymentType
import models.PeopleImage
import org.apache.pekko.actor.ActorRef
import org.apache.pekko.pattern.ask
import org.apache.pekko.util.Timeout
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import play.api.Logging
import service.image.PeopleImageUpdateActor.Remove
import service.image.PeopleImageUpdateActor.Update
import slick.jdbc.JdbcProfile

@Singleton
class IdentityRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider,
    @Named("PeopleImageUpdateActor") imageUpdater: Provider[ActorRef],
    implicit val ctx: ExecutionContext
) extends HasDatabaseConfigProvider[JdbcProfile]
    with CrudRepository[Identity]
    with Logging {
  import profile.api.*

  protected val tableQuery      = TableQuery[IdentityTable]
  private val peopleImagesQuery = TableQuery[PeopleImagesTable]

  import IdentityTable.given

  def list(): Future[Seq[Identity]] = list(None)

  def list(employmentType: Option[EmploymentType]): Future[Seq[Identity]] =
    db.run(tableQuery.filterOpt(employmentType)(_.employmentType === _).result).map(_.map(Identity.fromDbEntry))

  // Inserts into identity table and updates the person's image
  def create(input: Identity): Future[Identity] =
    for {
      _ <- db.run(tableQuery += Identity.toDbEntry(input))
      _ <- updateImage(input)
    } yield input

  // Updates identity. On success: refresh the person's image
  def update(id: String, input: Identity): Future[Int] = {
    val identity = tableQuery.filter(_.id === id)
    val action   = identity.forUpdate.result.headOption.flatMap {
      case Some(current) if current.kind != input.kind => DBIO.failed(new Identity.KindChangeNotAllowed)
      case Some(_)                                     => identity.update(Identity.toDbEntry(input))
      case None                                        => DBIO.successful(0)
    }
    for {
      updated <- db.run(action.transactionally)
      _       <- if updated > 0 then updateImage(input) else Future.unit
    } yield updated
  }

  /** Updates the image of a saved person. A failure is only logged, since the person is already committed. */
  private def updateImage(identity: Identity): Future[Unit] =
    identity match {
      case p: Person =>
        val message   = p.websiteUrl.fold(Remove(p.id))(Update(p.id, _))
        given Timeout = Timeout(10.seconds)
        (imageUpdater.get() ? message).map(_ => ()).recover {
          case NonFatal(e) =>
            logger.warn(s"saved ${p.id} without updating the image: ${e.getMessage}")
        }
      case _ => Future.unit
    }

  def getCampusIds(ids: List[String]): Future[Seq[CampusId]] =
    db.run(
      tableQuery
        .filter(a => a.id.inSet(ids) && a.isPerson && a.campusId.isDefined)
        .map(_.campusId.get)
        .result
        .map(_.map(CampusId.apply))
    )

  def allByIds(ids: List[String]): Future[List[CampusId]] =
    db.run(
      tableQuery
        .filter(a => a.campusId.isDefined && a.id.inSet(ids))
        .map(_.campusId)
        .result
        .map(_.collect { case Some(id) => CampusId(id) }.toList)
    )

  def allPeople(): Future[Seq[Person]] =
    db.run(tableQuery.filter(_.isPerson).result.map(_.map(Identity.toPersonUnsafe)))

  def allWithImages(employmentType: Option[EmploymentType]): Future[Seq[(IdentityDbEntry, Option[PeopleImage])]] =
    db.run(
      tableQuery
        .filterOpt(employmentType)(_.employmentType === _)
        .joinLeft(peopleImagesQuery)
        .on(_.id === _.person)
        .result
    )

  /** Replaces the images of all people except those in `keep`, who must not be part of `entries`. */
  def replaceImages(entries: Seq[PeopleImage], keep: Seq[String]): Future[Option[Int]] =
    db.run(
      (peopleImagesQuery.filterNot(_.person.inSet(keep)).delete >> (peopleImagesQuery ++= entries)).transactionally
    )

  def replaceImage(
      personId: String,
      expectedWebsiteUrl: Option[String],
      entry: Option[PeopleImage]
  ): Future[Int] =
    db.run(
      tableQuery
        .filter(_.id === personId)
        .map(_.websiteUrl)
        .forUpdate
        .result
        .headOption
        .flatMap {
          case Some(currentWebsiteUrl) if currentWebsiteUrl == expectedWebsiteUrl =>
            entry.fold(peopleImagesQuery.filter(_.person === personId).delete)(peopleImagesQuery.insertOrUpdate)
          case _ => DBIO.successful(0)
        }
        .transactionally
    )
}
