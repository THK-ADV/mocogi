package database.repo.schedule

import java.time.Instant
import java.util.UUID

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

final class SchedulePlanDraftRepositorySpec extends AnyWordSpec with Matchers {

  private val entryId = UUID.fromString("00000000-0000-0000-0000-000000000001")

  "SchedulePlanDraftRepository.validateSemesterEntries" should {
    "accept entries fully contained in the semester" in {
      val entries = Seq(
        (entryId, Instant.parse("2026-02-28T23:00:00Z"), Instant.parse("2026-08-31T22:00:00Z"))
      )

      SchedulePlanDraftRepository.validateSemesterEntries("sose_2026", entries) shouldBe Right(())
    }

    for (reason, start, end) <- List(
        ("starting before the semester", "2026-02-28T22:59:59Z", "2026-03-01T00:00:00Z"),
        ("starting at the exclusive semester end", "2026-08-31T22:00:00Z", "2026-08-31T23:00:00Z"),
        ("ending after the semester", "2026-08-31T21:00:00Z", "2026-08-31T22:00:01Z"),
        ("without a positive duration", "2026-04-01T10:00:00Z", "2026-04-01T10:00:00Z")
      )
    do
      s"reject an entry $reason" in {
        val entries = Seq((entryId, Instant.parse(start), Instant.parse(end)))
        SchedulePlanDraftRepository.validateSemesterEntries("sose_2026", entries) shouldBe
          Left(s"schedule entry draft $entryId is outside semester sose_2026")
      }
  }
}
