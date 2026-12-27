package models

import models.core.IDLabel
import play.api.libs.json.Writes

enum UniversityRole(val id: String, val deLabel: String, val enLabel: String) extends IDLabel {
  case SGL extends UniversityRole("sgl", "Studiengangsleitung", "Program Director")
  case PAV extends UniversityRole("pav", "Prüfungsausschussvorsitz", "Exam Director")

  override def toString = id
}

object UniversityRole {
  def apply(id: String): UniversityRole =
    id.toLowerCase match {
      case SGL.id => SGL
      case PAV.id => PAV
    }

  implicit def writes: Writes[UniversityRole] = Writes.of[IDLabel].contramap(identity)
}
