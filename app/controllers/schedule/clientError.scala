package controllers.schedule

import play.api.libs.json.Json
import play.api.mvc.Result
import play.api.mvc.Results.BadRequest
import play.api.mvc.Results.NotFound

private[schedule] val clientError: PartialFunction[Throwable, Result] = {
  case _: NoSuchElementException   => NotFound
  case e: IllegalArgumentException => BadRequest(Json.obj("message" -> e.getMessage))
}
