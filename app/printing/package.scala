import models.core.*

package object printing {
  def fmtDouble(d: Double): String =
    if (d % 1 == 0) d.toInt.toString
    else d.toString.replace('.', ',')

  def fmtIdentity(p: Identity): String =
    p match {
      case s: Identity.Person =>
        val base = s"${s.fullName} (${s.faculties.map(_.toUpperCase).mkString(", ")})"
        if s.title.nonEmpty then s"${s.title} $base" else base
      case g: Identity.Group =>
        g.label
      case u: Identity.Unknown =>
        u.label
    }
}
