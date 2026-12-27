package database.repo

import java.time.LocalDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import cats.data.NonEmptyList
import database.*
import database.table.*
import models.*
import models.core.Identity
import models.core.Specialization
import parsing.types.Module
import play.api.db.slick.DatabaseConfigProvider
import play.api.db.slick.HasDatabaseConfigProvider
import play.api.Logging
import slick.jdbc.JdbcProfile
import slick.jdbc.RowsPerStatement
import slick.jdbc.TransactionIsolation

@Singleton
final class ModuleRepository @Inject() (
    val dbConfigProvider: DatabaseConfigProvider,
    private implicit val ctx: ExecutionContext
) extends HasDatabaseConfigProvider[JdbcProfile]
    with Logging {

  import profile.api.*

  val tableQuery = TableQuery[ModuleTable]

  private val moduleRelationTable =
    TableQuery[ModuleRelationTable]

  private val moduleResponsibilityTable =
    TableQuery[ModuleResponsibilityTable]

  private val moduleAssessmentMethodTable =
    TableQuery[ModuleUsedAssessmentMethodTable]

  private val modulePOMandatoryTable =
    TableQuery[ModulePOMandatoryTable]

  private val modulePOOptionalTable =
    TableQuery[ModulePOOptionalTable]

  def createOrUpdateMany(modules: Seq[(Module, LocalDateTime)]) = {
    val metadata  = modules.map(_._1.metadata)
    val ids       = metadata.map(_.id)
    val relations = metadata.flatMap(moduleRelations)

    /** Delete all dependencies first so a child can move to another parent in the same batch. */
    val sync = DBIO.seq(
      tableQuery.insertOrUpdateAll(modules.map(toDbEntry), RowsPerStatement.One),
      deleteDependencies(ids),
      moduleRelationTable ++= relations,
      moduleResponsibilityTable ++= metadata.flatMap(responsibilities),
      moduleAssessmentMethodTable ++= metadata.flatMap(assessmentMethods),
      modulePOMandatoryTable ++= metadata.flatMap(mandatoryPOs),
      modulePOOptionalTable ++= metadata.flatMap(optionalPOs)
    )
    val actions = for {
      _           <- lockModuleBatch("module-sync", ids)
      oldChildren <- moduleRelationTable.filter(_.parent.inSetBind(ids)).map(_.child).result
      _           <- reconcilingExamsAndCourses(ids ++ oldChildren ++ relations.map(_.child))(sync)
    } yield ()
    db.run(actions.transactionally)
  }

  /**
   * Runs the module sync or deletion `sync` and then reconciles the exam and course assignments of the given modules,
   * see `exams.reconcile_module_exams` and `courses.reconcile_module_courses`. Whether a module has own exams or
   * courses depends on its type and relations, which only syncs and deletions change. The module rows are locked first,
   * which serializes with exam and course writes, before the modules with own exams and courses are read.
   */
  def reconcilingExamsAndCourses[A](modules: Seq[UUID])(sync: DBIO[A]): DBIO[A] = {
    import database.MyPostgresProfile.MyAPI.setUUIDArray
    val affected = tableQuery.filter(_.id.inSet(modules))
    for {
      _             <- affected.sortBy(_.id).map(_.id).forUpdate.result
      owningExams   <- affected.filter(_.hasOwnExams).map(_.id).result
      owningCourses <- affected.filter(_.hasOwnCourses).map(_.id).result
      result        <- sync
      _             <- sql"""SELECT exams.reconcile_module_exams(${modules.toList}::uuid[], ${owningExams.toList}::uuid[]),
                                 courses.reconcile_module_courses(${modules.toList}::uuid[], ${owningCourses.toList}::uuid[])"""
        .as[(Option[String], Option[String])]
    } yield result
  }

  def all() = retrieve(tableQuery)

  def get(id: UUID) = retrieve(tableQuery.filter(_.id === id))

  private def moduleCores =
    tableQuery.map(m => (m.id, m.title, m.abbrev)).result.map(_.map(ModuleCore.apply.tupled))

  def allModuleCore() = db.run(moduleCores)

  def allModuleCoreWithRelations(): Future[(Seq[ModuleCore], Map[UUID, Set[UUID]])] = {
    val action = for {
      cores     <- moduleCores
      relations <- moduleRelationTable.result
    } yield {
      val relationsByParent = relations
        .groupMap(_.parent)(_.child)
        .view
        .mapValues(_.toSet)
        .toMap

      cores -> relationsByParent
    }

    // repeatable read so that modules and relations describe the same snapshot
    db.run(action.transactionally.withTransactionIsolation(TransactionIsolation.RepeatableRead))
  }

  def allGenericModulesWithPOs(): Future[Seq[(ModuleCore, Seq[String])]] =
    db.run(
      tableQuery
        .filter(_.isGeneric)
        .join(modulePOMandatoryTable)
        .on(_.id === _.module)
        .map { case (m, po) => ((m.id, m.title, m.abbrev), po.po, po.specialization) }
        .result
        .map(
          _.groupBy(_._1)
            .map {
              case (m, pos) =>
                (ModuleCore(m._1, m._2, m._3), pos.map { case (_, po, spec) => spec.getOrElse(po) })
            }
            .toSeq
        )
    )

  def allFromPO(po: String | Specialization, activeOnly: Boolean): Future[Seq[(ModuleProtocol, LocalDateTime)]] = {
    val (poId, specialization) = po match
      case po: String        => (po, None)
      case s: Specialization => (s.po, Some(s.id))

    val assignments = modulePOMandatoryTable.map(a => (a.module, a.po, a.specialization)) ++
      modulePOOptionalTable.map(a => (a.module, a.po, a.specialization))
    val direct = assignments
      .filter(_._2 === poId)
      .filterOpt(specialization)((a, s) => a._3.isEmpty || a._3 === s)
      .map(_._1)
    val candidates = tableQuery.filterIf(activeOnly)(_.isActive())
    val parents    = candidates.filter(_.id.in(direct)).map(_.id)
    val children   = moduleRelationTable.filter(_.parent.in(parents)).map(_.child)
    retrieve(candidates.filter(m => m.id.in(direct) || m.id.in(children)))
  }

  def deleteDependencies(modules: Seq[UUID]) =
    DBIO.seq(
      modulePOOptionalTable.filter(_.module.inSetBind(modules)).delete,
      modulePOMandatoryTable.filter(_.module.inSetBind(modules)).delete,
      moduleAssessmentMethodTable.filter(_.module.inSetBind(modules)).delete,
      moduleResponsibilityTable.filter(_.module.inSetBind(modules)).delete,
      moduleRelationTable.filter(_.parent.inSetBind(modules)).delete
    )

  def deleteRelations(moduleId: UUID) =
    moduleRelationTable
      .filter(relation => relation.parent === moduleId || relation.child === moduleId)
      .delete

  def exists(module: UUID): Future[Boolean] = db.run(tableQuery.filter(_.id === module).exists.result)

  private def toDbEntry(module: Module, timestamp: LocalDateTime) =
    ModuleDbEntry(
      module.metadata.id,
      timestamp,
      module.metadata.title,
      module.metadata.abbrev,
      module.metadata.kind.id,
      module.metadata.ects,
      module.metadata.language.id,
      module.metadata.duration,
      module.metadata.season.id,
      module.metadata.workload,
      module.metadata.status.id,
      module.metadata.location.id,
      Examiner(
        module.metadata.examiner.first.id,
        module.metadata.examiner.second.id
      ),
      module.metadata.examPhases.map(_.id),
      module.metadata.participants,
      module.metadata.prerequisites.recommended.map(ModulePrerequisiteEntry.toProtocol),
      module.metadata.prerequisites.required.map(ModulePrerequisiteEntry.toProtocol),
      module.metadata.attendanceRequirement,
      module.metadata.assessmentPrerequisite,
      module.deContent,
      module.enContent
    )

  private def mandatoryPOs(metadata: Metadata) =
    metadata.pos.mandatory.map(po =>
      ModulePOMandatoryDbEntry(
        UUID.randomUUID(),
        metadata.id,
        po.po.id,
        po.specialization.map(_.id),
        po.recommendedSemester,
        po.recommendedSemesterPartTime
      )
    )

  private def optionalPOs(metadata: Metadata) =
    metadata.pos.optional.map(po =>
      ModulePOOptionalDbEntry(
        UUID.randomUUID(),
        metadata.id,
        po.po.id,
        po.specialization.map(_.id),
        po.instanceOf.id,
        po.partOfCatalog,
        po.recommendedSemester
      )
    )

  private def moduleRelations(metadata: Metadata): List[ModuleRelationDbEntry] =
    metadata.relation match {
      case Some(ModuleRelation(children)) =>
        children.toList.map(child => ModuleRelationDbEntry(metadata.id, child.id))
      case None =>
        Nil
    }

  private def responsibilities(metadata: Metadata): List[ModuleResponsibilityDbEntry] = {
    def entries(people: NonEmptyList[Identity], kind: ResponsibilityType) =
      people.toList.map(p => ModuleResponsibilityDbEntry(metadata.id, p.id, kind))

    entries(metadata.responsibilities.lecturers, ResponsibilityType.Lecturer) ++
      entries(metadata.responsibilities.moduleManagement, ResponsibilityType.ModuleManagement)
  }

  private def assessmentMethods(metadata: Metadata) =
    metadata.assessmentMethods.mandatory.distinctBy(_.method.id).map { m =>
      ModuleUsedAssessmentMethodDbEntry(
        UUID.randomUUID(),
        metadata.id,
        m.method.id,
        m.percentage,
        Option.when(m.precondition.nonEmpty)(m.precondition.map(_.id))
      )
    }

  private def retrieve(query: Query[ModuleTable, ModuleDbEntry, Seq]): Future[Seq[(ModuleProtocol, LocalDateTime)]] = {
    val action = query.result.flatMap { modules =>
      val moduleIds = modules.map(_.id).toSet

      if modules.isEmpty then DBIO.successful(Seq.empty)
      else
        for {
          relations         <- moduleRelationTable.filter(_.parent.inSetBind(moduleIds)).result
          responsibilities  <- moduleResponsibilityTable.filter(_.module.inSetBind(moduleIds)).result
          assessmentMethods <- moduleAssessmentMethodTable.filter(_.module.inSetBind(moduleIds)).result
          mandatoryPOs      <- modulePOMandatoryTable.filter(_.module.inSetBind(moduleIds)).result
          optionalPOs       <- modulePOOptionalTable.filter(_.module.inSetBind(moduleIds)).result
        } yield {
          val relationsByParent         = relations.groupMap(_.parent)(_.child)
          val responsibilitiesByModule  = responsibilities.groupBy(_.module)
          val assessmentMethodsByModule = assessmentMethods.groupBy(_.module)
          val mandatoryPOsByModule      = mandatoryPOs.groupBy(_.module)
          val optionalPOsByModule       = optionalPOs.groupBy(_.module)

          // a module without any responsibility is incomplete and cannot be assembled
          val incomplete = modules.filterNot(module => responsibilitiesByModule.contains(module.id))
          if incomplete.nonEmpty then {
            logger.error(s"skipping modules without responsibilities: ${incomplete.map(_.id).mkString(", ")}")
          }

          modules.flatMap { module =>
            responsibilitiesByModule.get(module.id).map { responsibilities =>
              val moduleManagement = responsibilities.collect {
                case responsibility if responsibility.responsibilityType == ResponsibilityType.ModuleManagement =>
                  responsibility.identity
              }.toSet
              val lecturer = responsibilities.collect {
                case responsibility if responsibility.responsibilityType == ResponsibilityType.Lecturer =>
                  responsibility.identity
              }.toSet
              val mandatoryAssessmentMethods = assessmentMethodsByModule
                .getOrElse(module.id, Seq.empty)
                .map(method =>
                  ModuleAssessmentMethodEntryProtocol(
                    method.assessmentMethod,
                    method.percentage,
                    method.precondition.getOrElse(Nil)
                  )
                )
                .toSet
              val poMandatory = mandatoryPOsByModule
                .getOrElse(module.id, Seq.empty)
                .map(po =>
                  ModulePOMandatoryProtocol(
                    po.po,
                    po.specialization,
                    po.recommendedSemester,
                    po.recommendedSemesterPartTime
                  )
                )
                .toSet
              val poOptional = optionalPOsByModule
                .getOrElse(module.id, Seq.empty)
                .map(po =>
                  models.ModulePOOptionalProtocol(
                    po.po,
                    po.specialization,
                    po.instanceOf,
                    po.partOfCatalog,
                    po.recommendedSemester
                  )
                )
                .toSet
              val relation = NonEmptyList
                .fromList(
                  relationsByParent
                    .getOrElse(module.id, Seq.empty)
                    .sortBy(_.toString)
                    .toList
                )
                .map(ModuleRelationProtocol.apply)

              (
                ModuleProtocol(
                  Some(module.id),
                  MetadataProtocol(
                    module.title,
                    module.abbrev,
                    module.moduleType,
                    module.ects,
                    module.language,
                    module.duration,
                    module.season,
                    module.workload,
                    module.status,
                    module.location,
                    module.participants,
                    relation,
                    NonEmptyList.fromListUnsafe(moduleManagement.toList),
                    NonEmptyList.fromListUnsafe(lecturer.toList),
                    ModuleAssessmentMethodsProtocol(mandatoryAssessmentMethods.toList),
                    module.examiner,
                    module.examPhases,
                    ModulePrerequisitesProtocol(module.recommendedPrerequisites, module.requiredPrerequisites),
                    ModulePOProtocol(poMandatory.toList, poOptional.toList),
                    module.attendanceRequirement,
                    module.assessmentPrerequisite
                  ),
                  module.deContent,
                  module.enContent
                ),
                module.lastModified
              )
            }
          }
        }
    }

    db.run(action.transactionally.withTransactionIsolation(TransactionIsolation.RepeatableRead))
  }
}
