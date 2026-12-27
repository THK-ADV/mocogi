package webhook

import java.time.LocalDateTime
import java.util.UUID

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.Promise

import git.*
import git.api.GitCommitService
import git.api.GitFileService
import logging.CorrelationId
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.actor.Props
import org.apache.pekko.testkit.TestActorRef
import org.apache.pekko.testkit.TestKit
import org.mockito.Mockito.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.mockito.MockitoSugar
import play.api.libs.json.Json
import service.ModuleImportService

final class MainPushEventHandlerSpec extends AnyFunSuite with MockitoSugar {
  test("only main pushes start an import and the import waits for the preview date") {
    given ActorSystem = ActorSystem("main-push-spec")
    try {
      given GitRepositoryConfig = GitRepositoryConfig(Branch("main"), Branch("preview"), "modules", "companions")
      val files                 = mock[GitFileService]
      val commits               = mock[GitCommitService]
      val imports               = mock[ModuleImportService]
      val actor                 = TestActorRef[MainPushEventHandler](
        Props(
          new MainPushEventHandler(files, commits, imports, summon[GitRepositoryConfig], ExecutionContext.parasitic)
        )
      )
      val id          = UUID.randomUUID()
      val path        = GitFilePath(id)
      val content     = GitFileContent("module")
      val previewDate = LocalDateTime.of(2026, 1, 1, 0, 0)
      val date        = Promise[Option[LocalDateTime]]()
      val expected    = List(ModuleFile(path, id, previewDate) -> content)
      when(files.downloadFileContent(path, Branch("main"))).thenReturn(Future.successful(Some(content)))
      when(commits.getCommitDate(path, Branch("preview"))).thenReturn(date.future)
      when(imports.importModules(expected)).thenReturn(Future.unit)

      def push(branch: String) =
        HandleEvent(
          Json.obj(
            "ref"     -> s"refs/heads/$branch",
            "before"  -> "a",
            "after"   -> "b",
            "commits" -> Json.arr(
              Json.obj(
                "id"        -> "b",
                "timestamp" -> "2026-02-01T00:00:00",
                "added"     -> Json.arr(path.value),
                "modified"  -> Json.arr()
              )
            )
          ),
          CorrelationId.random()
        )

      actor ! push("feature/main")
      verifyNoInteractions(files, commits, imports)
      actor ! push("main")
      verify(commits).getCommitDate(path, Branch("preview"))
      verifyNoInteractions(imports)
      date.success(Some(previewDate))
      verify(imports).importModules(expected)
    } finally TestKit.shutdownActorSystem(summon[ActorSystem])
  }
}
