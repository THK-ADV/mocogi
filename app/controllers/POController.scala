package controllers

import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.duration.*
import scala.concurrent.ExecutionContext

import play.api.libs.json.Json
import play.api.mvc.AbstractController
import play.api.mvc.ControllerComponents
import database.repo.core.PORepository

@Singleton
final class POController @Inject() (
    cc: ControllerComponents,
    repo: PORepository,
    cache: ResourceCache,
    implicit val ctx: ExecutionContext
) extends AbstractController(cc) {

  def all() =
    cache("pos", 1.hour) {
      Action.async { request =>
        val res =
          if request.getQueryString("valid").flatMap(_.toBooleanOption).getOrElse(true) then repo.allValid()
          else request.getQueryString("ids").fold(repo.list())(ids => repo.allWithIds(ids.split(',').toList))
        res.map(xs => Ok(Json.toJson(xs)))
      }
    }
}
