package service

import java.time.LocalDateTime
import java.util.UUID

import scala.concurrent.duration.*
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise

import cats.data.NonEmptyList
import database.repo.schedule.ModuleTeachingUnitRepository
import database.repo.ExamListRepository
import database.view.ModuleViewRepository
import git.*
import models.core.Identity
import models.Metadata
import org.mockito.Mockito.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.mockito.MockitoSugar
import parsing.types.Module
import parsing.types.ModuleResponsibilities
import service.pipeline.MetadataPipeline
import service.pipeline.Print

final class ModuleImportServiceSpec extends AnyFunSuite with Matchers with MockitoSugar {
  private val id       = UUID.randomUUID()
  private val date     = LocalDateTime.of(2026, 1, 1, 0, 0)
  private val file     = ModuleFile(GitFilePath(s"modules/$id.md"), id, date)
  private val files    = List(file -> GitFileContent("module"))
  private val managers = NonEmptyList.one(Identity.NN)

  private class Fixture {
    val pipeline      = mock[MetadataPipeline]
    val modules       = mock[ModuleService]
    val views         = mock[ModuleViewRepository]
    val permissions   = mock[ModuleUpdatePermissionService]
    val creations     = mock[ModuleCreationService]
    val teachingUnits = mock[ModuleTeachingUnitRepository]
    val exams         = mock[ExamListRepository]
    val service       = new ModuleImportService(
      pipeline,
      modules,
      views,
      permissions,
      creations,
      teachingUnits,
      exams,
      ExecutionContext.parasitic
    )

    val metadata   = mock[Metadata]
    val normalized = mock[Module]
    val parsed     = mock[Module]
    when(metadata.id).thenReturn(id)
    when(metadata.responsibilities).thenReturn(ModuleResponsibilities(managers, managers))
    when(normalized.metadata).thenReturn(metadata)
    when(parsed.normalized()).thenReturn(normalized)
    when(pipeline.parseValidateMany(Seq(Print("module"))))
      .thenReturn(Future.successful(Right(Seq(Print("module") -> parsed))))
  }

  test("an unmatched YAML ID fails the import before writing anything") {
    val f     = new Fixture
    val other = UUID.randomUUID()
    when(f.metadata.id).thenReturn(other)

    val error = intercept[IllegalArgumentException](Await.result(f.service.importModules(files), 5.seconds))

    error.getMessage should include(other.toString)
    verifyNoInteractions(f.modules, f.views, f.permissions, f.creations, f.teachingUnits, f.exams)
  }

  test("database steps await the preceding write and stop on failure") {
    val f     = new Fixture
    val saved = Promise[Unit]()
    val error = new IllegalStateException("cleanup failed")
    when(f.modules.createOrUpdateMany(Seq(f.normalized -> date))).thenReturn(saved.future)
    when(f.exams.removeUnrelatedModules(Seq(id))).thenReturn(Future.successful(1))
    when(f.views.refreshView()).thenReturn(Future.successful(1))
    when(f.permissions.overrideInherited(Seq(id -> managers))).thenReturn(Future.unit)
    when(f.creations.deleteMany(Seq(id))).thenReturn(Future.failed(error))

    val result = f.service.importModules(files)
    verifyNoInteractions(f.exams, f.views, f.permissions, f.creations, f.teachingUnits)
    saved.success(())

    intercept[IllegalStateException](Await.result(result, 5.seconds)) shouldBe error
    val order = org.mockito.Mockito.inOrder(f.modules, f.exams, f.views, f.permissions, f.creations)
    order.verify(f.modules).createOrUpdateMany(Seq(f.normalized -> date))
    order.verify(f.exams).removeUnrelatedModules(Seq(id))
    order.verify(f.views).refreshView()
    order.verify(f.permissions).overrideInherited(Seq(id -> managers))
    order.verify(f.creations).deleteMany(Seq(id))
    verifyNoInteractions(f.teachingUnits)
  }
}
