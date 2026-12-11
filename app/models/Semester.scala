package models

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month

import models.core.Label
import play.api.libs.json.Json
import play.api.libs.json.Writes

trait Semester extends Label {
  def id: String = s"${abbrev}_$year"
  def year: Int
  def abbrev: String
  def start: LocalDate
  def end: LocalDate
}

object Semester {

  private val wiseId = "wise"
  private val soseId = "sose"

  given Ordering[Semester] =
    (lhs, rhs) => {
      val yearRes = lhs.year.compareTo(rhs.year)
      if yearRes == 0 then {
        // wise is always the latest semester if the year is the same
        (lhs.abbrev, rhs.abbrev) match {
          case ("wise", "sose") => 1
          case ("sose", "wise") => -1
          case _                => 0
        }
      } else yearRes
    }

  def winter(_year: Int): Semester =
    new Semester {
      override def year: Int = _year

      def abbrev: String = wiseId

      def deLabel: String = "Wintersemester"

      def enLabel: String = "Winter semester"

      def start: LocalDate = LocalDate.of(year, Month.SEPTEMBER, 1)

      def end: LocalDate = LocalDate.of(year + 1, Month.MARCH, 1)
    }

  def summer(_year: Int): Semester =
    new Semester {
      override def year: Int = _year

      def abbrev: String = soseId

      def deLabel: String = "Sommersemester"

      def enLabel: String = "Summer semester"

      def start: LocalDate = LocalDate.of(year, Month.MARCH, 1)

      def end: LocalDate = LocalDate.of(year, Month.SEPTEMBER, 1)
    }

  private def soSeStart = Month.MARCH.getValue
  private def soSeEnd   = Month.AUGUST.getValue

  def apply(id: String): Semester = {
    val Array(abbrev, year) = id.split("_")
    abbrev match {
      case `wiseId` => winter(year.toInt)
      case `soseId` => summer(year.toInt)
    }
  }

  /**
   * Returns the [start, end) range of a semester.
   *
   * INVARIANT: Consecutive semesters must share identical boundaries
   * (WiSe end == following SoSe start, and vice versa), otherwise the
   * PostgreSQL range partitions would have gaps/overlaps and inserts
   * near the boundary would fail with "no partition found".
   */
  def dateRange(id: String): (LocalDateTime, LocalDateTime) = {
    require(id.matches("(wise|sose)_\\d{4}"), s"invalid semester: $id")
    val Array(abbrev, yearStr) = id.split("_")
    val year                   = yearStr.toInt
    abbrev match {
      case `wiseId` =>
        (LocalDate.of(year, Month.SEPTEMBER, 1).atStartOfDay, LocalDate.of(year + 1, Month.MARCH, 1).atStartOfDay())
      case `soseId` =>
        (LocalDate.of(year, Month.MARCH, 1).atStartOfDay, LocalDate.of(year, Month.SEPTEMBER, 1).atStartOfDay())
    }
  }

  def of(date: LocalDate = LocalDate.now): Semester = {
    val month = date.getMonth.getValue
    if month >= soSeStart && month <= soSeEnd then Semester.summer(date.getYear)
    else if month < soSeStart then Semester.winter(date.getYear - 1)
    else Semester.winter(date.getYear)
  }

  def next(date: LocalDate = LocalDate.now): Semester = {
    val month = date.getMonth.getValue
    // 03. - 08.
    if month >= soSeStart && month <= soSeEnd
    then winter(date.getYear)
    // 08. - 12.
    else if month >= soSeEnd && month <= 12 then summer(date.getYear + 1)
    // 01. - 03.
    else summer(date.getYear)
  }

  def currentAndNext(date: LocalDate = LocalDate.now): List[Semester] = List(of(date), next(date))

  implicit def writes: Writes[Semester] =
    s =>
      Json.obj(
        "id"      -> s.id,
        "abbrev"  -> s.abbrev,
        "year"    -> s.year,
        "deLabel" -> s.deLabel,
        "enLabel" -> s.enLabel,
        "start"   -> s.start,
        "end"     -> s.end
      )
}
