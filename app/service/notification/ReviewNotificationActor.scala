package service.notification

import java.util.Locale
import javax.inject.Inject
import javax.inject.Named

import scala.concurrent.ExecutionContext
import scala.util.Failure
import scala.util.Success

import auth.CampusId
import cats.data.NonEmptyList
import database.repo.ModuleReviewRepository
import models.PersonCore
import org.apache.pekko.actor.Actor
import org.apache.pekko.actor.ActorRef
import play.api.i18n.Lang
import play.api.i18n.MessagesApi
import play.api.Logging
import service.mail.MailActor.SendMail
import service.notification.ReviewNotificationActor.NotifyAllPendingReviews

object ReviewNotificationActor {
  final case class NotifyAllPendingReviews(dryRun: Boolean)
}

final class ReviewNotificationActor @Inject() (
    repo: ModuleReviewRepository,
    messages: MessagesApi,
    @Named("MailActor") mailActor: ActorRef,
    config: ReviewNotificationConfig,
    private implicit val ctx: ExecutionContext
) extends Actor
    with Logging {
  given Lang(Locale.GERMANY)

  override def receive = {
    case NotifyAllPendingReviews(dryRun) =>
      repo.getAllPending().onComplete {
        case Success(xs) =>
          val prefix = if dryRun then "[DRY] " else ""
          logger.info(s"${prefix}Sending emails to all recipients of pending reviews...")
          sendMail(xs, dryRun)
        case Failure(e) =>
          logger.error("Failed to retrieve all pending review from db", e)
      }
  }

  private def sendMail(reviews: Seq[ModuleReviewRepository.PendingModuleReview], dryRun: Boolean): Unit = {
    reviews
      .groupBy(_.director)
      .foreach {
        case (PersonCore(_, _, _, Some(campusId)), xs) =>
          val subject = messages("module_review.notification.subject")
          val body    = StringBuilder()
          body.append(messages("module_review.notification.opening"))
          body.append('\n')

          xs.groupBy(_.module).foreach {
            case (module, xs) =>
              val entry  = xs.head
              val author = (entry.moduleAuthor.firstname, entry.moduleAuthor.lastname) match {
                case (Some(firstname), Some(lastname)) => s"$firstname $lastname"
                case _                                 => entry.moduleAuthor.id
              }
              body.append("\n- ")
              body.append(
                messages(
                  "module_review.notification.body",
                  s"${module.title} (${module.abbrev})",
                  author,
                  s"${entry.reviewStudyProgramLabel} (${entry.reviewDegreeLabel})",
                )
              )
          }
          body.append("\n\n")
          body.append(messages("module_review.notification.action", config.pendingReviewsUrl))
          body.append("\n\n")
          body.append(messages("module_review.notification.closing"))

          val receiver = if dryRun then "alexander.dobrynin@th-koeln.de" else CampusId(campusId).toMailAddress
          mailActor ! SendMail(subject, body.toString(), NonEmptyList.one(receiver), Nil)
        case (dir, _) =>
          logger.info(s"no mail address found for user ${dir.id}")
      }
  }
}
