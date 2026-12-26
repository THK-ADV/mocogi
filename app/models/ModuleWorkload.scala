package models

import play.api.libs.json.Format
import play.api.libs.json.Json

case class ModuleWorkload(
    lecture: Int,
    seminar: Int,
    practical: Int,
    exercise: Int,
    projectSupervision: Int,
    projectWork: Int
) {
  def sum() = lecture + seminar + practical + exercise + projectSupervision + projectWork

  def selfStudy(totalHours: Int): Int = totalHours - sum()
}

object ModuleWorkload {
  given Format[ModuleWorkload] = Json.format

  def totalHours(ects: Double, ectsFactor: Int): Int = (ects * ectsFactor).toInt
}
