package models

enum ResponsibilityType(val id: String) {
  case ModuleManagement extends ResponsibilityType("module_management")
  case Lecturer         extends ResponsibilityType("lecturer")

  override def toString = id
}

object ResponsibilityType {
  def apply(id: String): ResponsibilityType =
    id match {
      case Lecturer.id         => Lecturer
      case ModuleManagement.id => ModuleManagement
    }
}
