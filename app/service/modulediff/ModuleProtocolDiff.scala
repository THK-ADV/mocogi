package service.modulediff

import cats.data.NonEmptyList
import models.ModuleProtocol

object ModuleProtocolDiff {

  /** Decides whether a value of a module property counts as empty. */
  private trait Empty[A] {
    def isEmpty(a: A): Boolean
  }

  private object Empty {
    given Empty[String]               = _.isEmpty
    given Empty[Int]                  = _ == 0
    given Empty[Double]               = _ == 0
    given [A]: Empty[Option[A]]       = _.isEmpty
    given [A]: Empty[List[A]]         = _.isEmpty
    given [A]: Empty[NonEmptyList[A]] = _ => false
  }

  /** A tracked module property identified by its key. */
  private final class Field[A](val key: String, get: ModuleProtocol => A)(using empty: Empty[A]) {
    def changed(a: ModuleProtocol, b: ModuleProtocol): Boolean = get(a) != get(b)
    def isEmpty(p: ModuleProtocol): Boolean                    = empty.isEmpty(get(p))
  }

  private val fields: List[Field[?]] = List(
    Field("deContent.learningOutcome", _.deContent.learningOutcome),
    Field("deContent.content", _.deContent.content),
    Field("deContent.teachingAndLearningMethods", _.deContent.teachingAndLearningMethods),
    Field("deContent.recommendedReading", _.deContent.recommendedReading),
    Field("deContent.particularities", _.deContent.particularities),
    Field("enContent.learningOutcome", _.enContent.learningOutcome),
    Field("enContent.content", _.enContent.content),
    Field("enContent.teachingAndLearningMethods", _.enContent.teachingAndLearningMethods),
    Field("enContent.recommendedReading", _.enContent.recommendedReading),
    Field("enContent.particularities", _.enContent.particularities),
    Field("metadata.title", _.metadata.title),
    Field("metadata.abbrev", _.metadata.abbrev),
    Field("metadata.moduleType", _.metadata.moduleType),
    Field("metadata.ects", _.metadata.ects),
    Field("metadata.language", _.metadata.language),
    Field("metadata.duration", _.metadata.duration),
    Field("metadata.season", _.metadata.season),
    Field("metadata.workload.lecture", _.metadata.workload.lecture),
    Field("metadata.workload.seminar", _.metadata.workload.seminar),
    Field("metadata.workload.practical", _.metadata.workload.practical),
    Field("metadata.workload.exercise", _.metadata.workload.exercise),
    Field("metadata.workload.projectSupervision", _.metadata.workload.projectSupervision),
    Field("metadata.workload.projectWork", _.metadata.workload.projectWork),
    Field("metadata.status", _.metadata.status),
    Field("metadata.location", _.metadata.location),
    Field("metadata.participants", _.metadata.participants),
    Field("metadata.moduleRelation", _.metadata.moduleRelation),
    Field("metadata.moduleManagement", _.metadata.moduleManagement),
    Field("metadata.lecturers", _.metadata.lecturers),
    Field("metadata.assessmentMethods.mandatory", _.metadata.assessmentMethods.mandatory),
    Field("metadata.examiner.first", _.metadata.examiner.first),
    Field("metadata.examiner.second", _.metadata.examiner.second),
    Field("metadata.examPhases", _.metadata.examPhases),
    Field("metadata.prerequisites.recommended", _.metadata.prerequisites.recommended),
    Field("metadata.prerequisites.required", _.metadata.prerequisites.required),
    Field("metadata.po.mandatory", _.metadata.po.mandatory),
    Field("metadata.po.optional", _.metadata.po.optional),
    Field("metadata.taughtWith", _.metadata.taughtWith),
    Field("metadata.attendanceRequirement", _.metadata.attendanceRequirement),
    Field("metadata.assessmentPrerequisite", _.metadata.assessmentPrerequisite),
  )

  /** All tracked keys. */
  val keys: Set[String] = fields.map(_.key).toSet

  /** Keys whose normalized values differ between `a` and `b`. */
  def changedKeys(a: ModuleProtocol, b: ModuleProtocol): Set[String] = {
    val (na, nb) = (a.normalize(), b.normalize())
    fields.filter(_.changed(na, nb)).map(_.key).toSet
  }

  /**
   * Keys in which `p` differs from the published `origin`, or all keys with non-empty values if the module has no
   * origin yet.
   */
  def modifiedKeys(origin: Option[ModuleProtocol], p: ModuleProtocol): Set[String] =
    origin.fold(nonEmptyKeys(p))(changedKeys(_, p))

  private def nonEmptyKeys(p: ModuleProtocol): Set[String] = {
    val np = p.normalize()
    fields.filterNot(_.isEmpty(np)).map(_.key).toSet
  }
}
