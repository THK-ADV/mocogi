import scala.collection.Seq

import git.Branch
import logging.warnC
import logging.CorrelationId
import play.api.libs.json.JsPath
import play.api.libs.json.JsResult
import play.api.libs.json.JsValue
import play.api.libs.json.JsonValidationError
import play.api.Logger

package object webhook {
  case class HandleEvent(json: JsValue, correlationId: CorrelationId)

  def parseBranch(json: JsValue): JsResult[Branch] =
    json.\("ref").validate[String].map(ref => Branch(ref.stripPrefix("refs/heads/")))

  def logInvalidPayload(logger: Logger, event: String, errors: Seq[(JsPath, Seq[JsonValidationError])])(
      using CorrelationId
  ): Unit =
    logger.warnC(s"$event skipped reason=invalid_event_payload errors=${errors.flatMap(_._2).mkString(", ")}")
}
