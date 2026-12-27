package models

import models.core.IDLabel
import play.api.libs.json.Writes

enum ModuleReviewStatus(val id: String, val deLabel: String, val enLabel: String) extends IDLabel {
  case Approved extends ModuleReviewStatus("approved", "Genehmigt", "Approved")
  case Rejected extends ModuleReviewStatus("rejected", "Abgelehnt", "Rejected")
  case Pending  extends ModuleReviewStatus("pending", "Ausstehend", "Pending")

  def isRejected = this == Rejected
}

object ModuleReviewStatus {
  def apply(id: String): ModuleReviewStatus =
    id match {
      case Approved.id => Approved
      case Rejected.id => Rejected
      case Pending.id  => Pending
    }

  implicit def writes: Writes[ModuleReviewStatus] = Writes.of[IDLabel].contramap(identity)
}
