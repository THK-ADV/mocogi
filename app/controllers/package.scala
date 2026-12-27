import scala.concurrent.duration.Duration

import cats.syntax.either.*
import cats.syntax.traverse.*
import models.Semester
import play.api.cache.Cached
import play.api.http.HeaderNames.CACHE_CONTROL
import play.api.libs.json.Json
import play.api.mvc.EssentialAction
import play.api.mvc.RequestHeader
import play.api.mvc.Result
import play.api.mvc.Results.BadRequest

package object controllers {

  extension (cached: Cached) {

    /**
     * Use for reads where time-based expiry is sufficient: caches the chosen status with Play's ETag/Expires
     * and conditional 304 responses. The key must distinguish every response variant (URI, language, etc.).
     * `Cache-Control: no-cache` runs the action directly, bypassing both cache reads and writes; it does not
     * evict or refresh an existing entry. Use `ResourceCache` for public reads needing write invalidation
     * and server-only caching. Never put authorization inside a shared cached action: cache hits skip it.
     */
    def unlessNoCache(key: RequestHeader => String, status: Int, duration: Duration)(
        action: EssentialAction
    ): EssentialAction = {
      val cachedAction = cached.status(key, status, duration)(action)
      EssentialAction { rh =>
        val noCache =
          rh.headers.getAll(CACHE_CONTROL).iterator.flatMap(_.split(',')).exists(_.trim.equalsIgnoreCase("no-cache"))
        if noCache then action(rh)
        else cachedAction(rh)
      }
    }
  }

  extension (self: RequestHeader) {
    private[controllers] def semesterFilter: Either[Result, Option[String]] =
      self.getQueryString("semester").traverse { value =>
        Either
          .catchNonFatal(Semester(value).id)
          .leftMap(_ => BadRequest(Json.obj("message" -> s"invalid semester: $value")))
      }

    def isExtended: Boolean =
      self
        .getQueryString("extend")
        .flatMap(_.toBooleanOption)
        .getOrElse(false)
  }

  private[controllers] def singleLine(field: String, raw: String): Either[String, String] = {
    val trimmed = raw.trim
    Either.cond(
      trimmed.nonEmpty && !trimmed.exists(c => c == '\n' || c == '\r'),
      trimmed,
      s"$field must be a non-empty single-line string"
    )
  }

  object MimeTypes {
    val PDF  = "application/pdf"
    val WORD = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
  }
}
