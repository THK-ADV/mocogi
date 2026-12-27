package models

enum ModuleDraftSource(val id: String) {
  case Added    extends ModuleDraftSource("added")
  case Modified extends ModuleDraftSource("modified")

  def isAdded: Boolean = this == Added

  override def toString = id
}

object ModuleDraftSource {
  def apply(id: String): ModuleDraftSource =
    id.toLowerCase match {
      case Added.id    => Added
      case Modified.id => Modified
    }
}
