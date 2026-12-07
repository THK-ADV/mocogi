package controllers

import javax.inject.Inject

import scala.concurrent.duration.*
import scala.concurrent.ExecutionContext

import controllers.json.NelWrites
import models.core.ExamPhases.ExamPhase
import play.api.cache.Cached
import play.api.i18n.Lang
import play.api.libs.json.Json
import play.api.mvc.AbstractController
import play.api.mvc.ControllerComponents

final class ExamPhaseController @Inject() (
    cc: ControllerComponents,
    cached: Cached,
    implicit val ctx: ExecutionContext
) extends AbstractController(cc)
    with NelWrites {
  def all() =
    cached.unlessNoCache(r => r.method + r.uri, 200, 1.hour) {
      Action { _ =>
        val messages = cc.messagesApi.preferred(Seq(Lang("de")))
        Ok(
          Json.toJson(
            ExamPhase.all.map(e =>
              Json.obj(
                "id"         -> e.id,
                "label"      -> messages(s"exam_phase.label.${e.id}"),
                "abbrev"     -> messages(s"exam_phase.short.${e.id}"),
                "deprecated" -> ExamPhase.deprecated(e)
              )
            )
          )
        )
      }
    }
}
