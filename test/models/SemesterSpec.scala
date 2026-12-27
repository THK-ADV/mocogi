package models

import java.time.LocalDate
import java.time.Month

import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec
import play.api.libs.json.Json

final class SemesterSpec extends AnyWordSpec with Matchers {

  "A Semester" should {

    "build its id from abbrev and year" in {
      Semester.winter(2025).id shouldBe "wise_2025"
      Semester.summer(2026).id shouldBe "sose_2026"
    }

    "expose correct labels and date ranges for winter" in {
      val s = Semester.winter(2025)
      s.abbrev shouldBe "wise"
      s.year shouldBe 2025
      s.deLabel shouldBe "Wintersemester"
      s.enLabel shouldBe "Winter semester"
      s.start shouldBe LocalDate.of(2025, Month.SEPTEMBER, 1)
      s.end shouldBe LocalDate.of(2026, Month.MARCH, 1)
    }

    "expose correct labels and date ranges for summer" in {
      val s = Semester.summer(2026)
      s.abbrev shouldBe "sose"
      s.year shouldBe 2026
      s.deLabel shouldBe "Sommersemester"
      s.enLabel shouldBe "Summer semester"
      s.start shouldBe LocalDate.of(2026, Month.MARCH, 1)
      s.end shouldBe LocalDate.of(2026, Month.SEPTEMBER, 1)
    }
  }

  "Semester.apply" should {

    "parse a winter id" in {
      val s = Semester("wise_2025")
      s.abbrev shouldBe "wise"
      s.year shouldBe 2025
    }

    "parse a summer id" in {
      val s = Semester("sose_2026")
      s.abbrev shouldBe "sose"
      s.year shouldBe 2026
    }

    "round-trip via id" in {
      val s = Semester.winter(2030)
      Semester(s.id).id shouldBe s.id
    }
  }

  "Semester ordering" should {

    "compare semesters chronologically in both directions" in {
      val summer   = Semester.summer(2025)
      val winter   = Semester.winter(2025)
      val ordering = Ordering[Semester]
      ordering.compare(Semester.winter(2024), summer) should be < 0
      ordering.compare(winter, summer) should be > 0
      ordering.compare(summer, winter) should be < 0
      ordering.compare(summer, Semester.summer(2025)) shouldBe 0
    }

    "sort a mixed list chronologically" in {
      val unsorted = List(
        Semester.winter(2025),
        Semester.summer(2024),
        Semester.summer(2025),
        Semester.winter(2024)
      )
      unsorted.sorted.map(_.id) shouldBe List(
        "sose_2024",
        "wise_2024",
        "sose_2025",
        "wise_2025"
      )
    }
  }

  "Semester.dateRange" should {

    "return [start, end) for winter aligned with the label dates" in {
      val (start, end) = Semester.dateRange("wise_2025")
      start shouldBe LocalDate.of(2025, Month.SEPTEMBER, 1).atStartOfDay
      end shouldBe LocalDate.of(2026, Month.MARCH, 1).atStartOfDay
    }

    "return [start, end) for summer aligned with the label dates" in {
      val (start, end) = Semester.dateRange("sose_2026")
      start shouldBe LocalDate.of(2026, Month.MARCH, 1).atStartOfDay
      end shouldBe LocalDate.of(2026, Month.SEPTEMBER, 1).atStartOfDay
    }

    "keep PostgreSQL range partitions aligned across consecutive semesters" in {
      val ids    = List("sose_2025", "wise_2025", "sose_2026", "wise_2026", "sose_2027")
      val ranges = ids.map(Semester.dateRange)
      ranges.init.map(_._2) shouldBe ranges.tail.map(_._1)
    }
  }

  "Semester.of, next and currentAndNext" should {
    for (first, last, current, next) <- List(
        ("2025-01-01", "2025-02-28", "wise_2024", "sose_2025"),
        ("2025-03-01", "2025-08-31", "sose_2025", "wise_2025"),
        ("2025-09-01", "2026-02-28", "wise_2025", "sose_2026"),
        ("2026-03-01", "2026-08-31", "sose_2026", "wise_2026"),
        ("2026-09-01", "2026-12-31", "wise_2026", "sose_2027")
      )
    do
      s"return $current followed by $next from $first through $last" in {
        val end = LocalDate.parse(last)
        Iterator.iterate(LocalDate.parse(first))(_.plusDays(1)).takeWhile(!_.isAfter(end)).foreach { date =>
          withClue(date) {
            val semester  = Semester.of(date)
            val following = Semester.next(date)
            semester.id shouldBe current
            following.id shouldBe next
            Ordering[Semester].compare(following, semester) should be > 0
            Semester.currentAndNext(date).map(_.id) shouldBe List(current, next)
          }
        }
      }
  }

  "Semester JSON writes" should {

    "serialize all fields" in {
      val json = Json.toJson(Semester.winter(2025))(using Semester.writes)
      (json \ "id").as[String] shouldBe "wise_2025"
      (json \ "abbrev").as[String] shouldBe "wise"
      (json \ "year").as[Int] shouldBe 2025
      (json \ "deLabel").as[String] shouldBe "Wintersemester"
      (json \ "enLabel").as[String] shouldBe "Winter semester"
      (json \ "start").as[String] shouldBe "2025-09-01"
      (json \ "end").as[String] shouldBe "2026-03-01"
    }
  }
}
