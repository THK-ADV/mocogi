package database.table.core

import database.table.IDLabelColumn
import database.Schema
import models.core.Degree
import slick.jdbc.PostgresProfile.api.*

private[database] final class DegreeTable(tag: Tag)
    extends Table[Degree](tag, Some(Schema.Core.name), "degree")
    with IDLabelColumn {

  def deDesc = column[String]("de_desc")

  def enDesc = column[String]("en_desc")

  override def * =
    (
      id,
      deLabel,
      deDesc,
      enLabel,
      enDesc
    ) <> (Degree.apply.tupled, Degree.unapply)
}
