package validation

import java.util.UUID

import scala.collection.mutable.ListBuffer

import cats.data.NonEmptyList
import cats.syntax.all.*
import models.*
import parsing.types.*

type Validation[A] = Either[List[String], A]

object MetadataValidator {

  private type Lookup = UUID => Option[ModuleCore]

  def assessmentMethods(am: ModuleAssessmentMethods): Validation[ModuleAssessmentMethods] = {
    val sum = am.mandatory.iterator.flatMap(_.percentage).sum
    Either.cond(sum == 0 || sum == 100.0, am, List(s"mandatory sum must be null or 100, but was $sum"))
  }

  def participants(participants: Option[ModuleParticipants]): Validation[Option[ModuleParticipants]] = {
    val errs = participants.toList.flatMap { p =>
      List(
        Option.when(p.min < 0)(s"participants min must be positive, but was ${p.min}"),
        Option.when(p.max < 0)(s"participants max must be positive, but was ${p.max}"),
        Option.when(p.min >= p.max)(s"participants min must be lower than max. min: ${p.min}, max: ${p.max}")
      ).flatten
    }
    Either.cond(errs.isEmpty, participants, errs)
  }

  def ects(value: Double): Validation[Double] =
    Either.cond(value != 0, value, List("ects value must be set"))

  def workload(workload: ModuleWorkload, ects: Double, ectsFactors: IterableOnce[Int]): Validation[ModuleWorkload] =
    ectsFactors.iterator.minOption match {
      case Some(factor) if workload.selfStudy(ModuleWorkload.totalHours(ects, factor)) < 0 =>
        Left(List(s"workload's self study must be positive to match ects $ects and ectsFactor $factor"))
      case _ => Right(workload)
    }

  private def resolveModule(label: String, lookup: Lookup)(id: UUID): Validation[ModuleCore] =
    lookup(id).toRight(List(s"module in '$label' not found: $id"))

  def resolveModules(label: String, lookup: Lookup)(ids: List[UUID]): Validation[List[ModuleCore]] =
    ids.parTraverse(resolveModule(label, lookup))

  def prerequisite(label: String, lookup: Lookup)(
      entry: Option[ParsedPrerequisiteEntry]
  ): Validation[Option[ModulePrerequisiteEntry]] =
    entry.traverse(e => resolveModules(label, lookup)(e.modules).map(ModulePrerequisiteEntry(e.text, _)))

  def prerequisites(lookup: Lookup)(p: ParsedPrerequisites): Validation[ModulePrerequisites] =
    (
      prerequisite("recommended prerequisites", lookup)(p.recommended),
      prerequisite("required prerequisites", lookup)(p.required)
    ).parMapN(ModulePrerequisites.apply)

  def optionalPos(lookup: Lookup)(entries: List[ParsedPOOptional]): Validation[List[ModulePOOptional]] =
    entries.parTraverse { entry =>
      resolveModule("po optional", lookup)(entry.instanceOf).map { module =>
        ModulePOOptional(entry.po, entry.specialization, module, entry.partOfCatalog, entry.recommendedSemester)
      }
    }

  def pos(lookup: Lookup)(pos: ParsedPOs): Validation[ModulePOs] =
    optionalPos(lookup)(pos.optional).map(ModulePOs(pos.mandatory, _))

  def moduleRelation(moduleId: UUID, lookup: Lookup, graph: ModuleRelationGraph)(
      relation: Option[NonEmptyList[UUID]]
  ): Validation[Option[ModuleRelation]] =
    (
      moduleRelationGraph(moduleId, graph)(relation),
      relation.traverse(_.parTraverse(resolveModule("module relation", lookup)).map(ModuleRelation.apply))
    ).parMapN((_, resolved) => resolved)

  /**
   * Ensures that the relation graph stays a forest of depth one: no module is both a parent and a
   * child, and every child has exactly one parent.
   */
  def moduleRelationGraph(moduleId: UUID, graph: ModuleRelationGraph)(
      relation: Option[NonEmptyList[UUID]]
  ): Validation[Option[NonEmptyList[UUID]]] = {
    val children = relation.toList.flatMap(_.toList)
    val resolved = graph.updated(moduleId, relation)
    val errors   = ListBuffer.empty[String]

    if children.contains(moduleId) then errors += s"module relation must not reference itself: $moduleId"

    val distinct   = children.distinct
    val duplicates = children.diff(distinct).distinct.sortBy(_.toString)
    if duplicates.nonEmpty then errors += s"module relation contains duplicate children: ${duplicates.mkString(", ")}"

    distinct.sortBy(_.toString).foreach { child =>
      val parents = resolved.parentsOf(child)
      if parents.size > 1 then
        errors += s"module relation child $child has multiple parents: ${parents.toList.sortBy(_.toString).mkString(", ")}"
      if child != moduleId && resolved.isParent(child) then errors += s"modules cannot be both parent and child: $child"
    }

    if children.nonEmpty && resolved.parentsOf(moduleId).exists(_ != moduleId) then
      errors += s"modules cannot be both parent and child: $moduleId"

    Either.cond(errors.isEmpty, relation, errors.toList)
  }

  def nonEmptyString(label: String)(s: String): Validation[String] =
    Either.cond(s.nonEmpty, s, List(s"$label must be set, but was empty"))

  def validate(lookup: Lookup, graph: ModuleRelationGraph)(m: ParsedMetadata): Validation[Metadata] =
    (
      nonEmptyString("title")(m.title),
      nonEmptyString("abbrev")(m.abbrev),
      assessmentMethods(m.assessmentMethods),
      participants(m.participants),
      ects(m.credits),
      workload(
        m.workload,
        m.credits,
        m.pos.mandatory.iterator.map(_.po.ectsFactor) ++ m.pos.optional.iterator.map(_.po.ectsFactor)
      ),
      prerequisites(lookup)(m.prerequisites),
      pos(lookup)(m.pos),
      moduleRelation(m.id, lookup, graph)(m.relation)
    ).parMapN { (title, abbrev, assessmentMethods, participants, ects, workload, prerequisites, pos, relation) =>
      Metadata(
        m.id,
        title,
        abbrev,
        m.kind,
        relation,
        ects,
        m.language,
        m.duration,
        m.season,
        m.responsibilities,
        assessmentMethods,
        m.examiner,
        m.examPhases,
        workload,
        prerequisites,
        m.status,
        m.location,
        pos,
        participants,
        m.attendanceRequirement,
        m.assessmentPrerequisite
      )
    }

  /**
   * Validates each module against the relation graph that results from applying all of their
   * relations, so that modules of the same batch cannot claim the same child.
   */
  def validateMany(
      metadata: Seq[ParsedMetadata],
      lookup: Lookup,
      graph: ModuleRelationGraph
  ): Seq[Validation[Metadata]] = {
    val resolved = metadata.foldLeft(graph)((acc, module) => acc.updated(module.id, module.relation))
    metadata.map(validate(lookup, resolved))
  }
}
