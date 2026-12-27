package service

import javax.inject.Inject
import javax.inject.Singleton

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import database.repo.schedule.ModuleTeachingUnitRepository
import database.repo.ExamListRepository
import database.view.ModuleViewRepository
import git.GitFileContent
import git.ModuleFile
import service.pipeline.MetadataPipeline
import service.pipeline.Print

/** Imports modules published on main into the database. */
@Singleton
final class ModuleImportService @Inject() (
    pipeline: MetadataPipeline,
    moduleService: ModuleService,
    moduleViewRepository: ModuleViewRepository,
    moduleUpdatePermissionService: ModuleUpdatePermissionService,
    moduleCreationService: ModuleCreationService,
    moduleTeachingUnitRepository: ModuleTeachingUnitRepository,
    examListRepository: ExamListRepository,
    implicit val ctx: ExecutionContext
) {

  /** Validates `files` together and imports them. Fails without any change if one of them is invalid. */
  def importModules(files: Seq[(ModuleFile, GitFileContent)]): Future[Unit] =
    if files.isEmpty then Future.unit
    else
      pipeline.parseValidateMany(files.map((_, content) => Print(content.value))).flatMap {
        case Left(errors) =>
          Future.failed(
            IllegalArgumentException(s"${errors.size} invalid modules: ${errors.map(_.getMessage).mkString(" | ")}")
          )
        case Right(validated) =>
          val lastModified = files.reverseIterator.map((file, _) => file.id -> file.lastModified).toMap
          val modules      = validated.map(_._2.normalized())
          val ids          = modules.map(_.metadata.id)
          val entries      = modules.map { m =>
            val date = lastModified.getOrElse(
              m.metadata.id,
              throw IllegalArgumentException(s"No file for module ${m.metadata.id}")
            )
            m -> date
          }
          for {
            _ <- moduleService.createOrUpdateMany(entries)
            _ <- examListRepository.removeUnrelatedModules(ids)
            _ <- moduleViewRepository.refreshView()
            _ <- moduleUpdatePermissionService.overrideInherited(
              modules.map(m => (m.metadata.id, m.metadata.responsibilities.moduleManagement))
            )
            _ <- moduleCreationService.deleteMany(ids)
            _ <- moduleTeachingUnitRepository.update(modules.map { m =>
              val pos = m.metadata.pos
              (m.metadata.id, (pos.mandatory.map(_.po.id) ++ pos.optional.map(_.po.id)).distinct)
            })
          } yield ()
      }
}
