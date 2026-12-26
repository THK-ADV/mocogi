package controllers

import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.duration.*
import scala.concurrent.ExecutionContext

import database.view.StudyProgramViewRepository
import play.api.libs.json.Json
import play.api.mvc.AbstractController
import play.api.mvc.ControllerComponents

@Singleton
final class StudyProgramController @Inject() (
    cc: ControllerComponents,
    studyProgramViewRepo: StudyProgramViewRepository,
    cache: ResourceCache,
    implicit val ctx: ExecutionContext
) extends AbstractController(cc) {

  def all() =
    cache("studyprograms", 1.hour) {
      Action.async { request =>
        val res =
          if request.getQueryString("filter").contains("currently-active") then studyProgramViewRepo.currentlyActive()
          else studyProgramViewRepo.notExpired()
        res.map(res => Ok(Json.toJson(res)))
      }
    }
}
