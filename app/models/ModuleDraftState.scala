package models

import models.core.IDLabel
import play.api.libs.json.Writes

/** Keep the states in sync with `get_modules_for_user` in functions.sql. */
enum ModuleDraftState(val id: String, val deLabel: String, val enLabel: String) extends IDLabel {
  case Published      extends ModuleDraftState("published", "Veröffentlicht", "Published")
  case ValidForReview extends ModuleDraftState("valid_for_review", "Bereit zum Review", "Valid for review")
  case ValidForPublication
      extends ModuleDraftState("valid_for_publication", "Bereit zur Veröffentlichung", "Valid for publication")
  case WaitingForChanges extends ModuleDraftState("waiting_for_changes", "Warte auf Änderungen", "Waiting for changes")
  case WaitingForReview  extends ModuleDraftState("waiting_for_review", "Warte auf Review", "Waiting for review")
  case WaitingForPublication
      extends ModuleDraftState("waiting_for_publication", "Warte auf Veröffentlichung", "Waiting for publication")
  case Unknown extends ModuleDraftState("unknown", "Unbekannt", "Unknown")
}

object ModuleDraftState {
  implicit def writes: Writes[ModuleDraftState] = Writes.of[IDLabel].contramap(identity)
}
