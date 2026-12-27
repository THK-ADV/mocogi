package helper

import models.core.Identity
import models.EmploymentType.WMA

trait FakeIdentities {
  protected lazy val ald = Identity.Person(
    "ald",
    "Dobrynin",
    "Alexander",
    "M.Sc.",
    List("f10"),
    "ad",
    Some("ald"),
    isActive = true,
    WMA,
    None
  )

  protected lazy val abe = Identity.Person(
    "abe",
    "Bertels",
    "Anja",
    "B.Sc.",
    List("f10"),
    "ab",
    Some("abe"),
    isActive = true,
    WMA,
    None,
  )

  implicit def fakeIdentities: Seq[Identity] =
    Seq(
      ald,
      abe,
      Identity.Person(
        "ddu",
        "Dubbert",
        "Dennis",
        "M.Sc.",
        List("f10"),
        "dd",
        None,
        isActive = true,
        WMA,
        None
      ),
      unknown
    )

  def unknown = Identity.NN
}
