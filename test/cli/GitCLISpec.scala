package cli

import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

import scala.concurrent.blocking
import scala.concurrent.duration.DurationInt
import scala.concurrent.Await
import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.Future
import scala.sys.process.Process
import scala.sys.process.ProcessLogger

import git.Branch
import git.GitRepositoryConfig
import ops.FileOps.deleteDirectory
import org.scalatest.concurrent.Eventually
import org.scalatest.matchers.should.Matchers
import org.scalatest.time.Seconds
import org.scalatest.time.Span
import org.scalatest.wordspec.AnyWordSpec

final class GitCLISpec extends AnyWordSpec with Matchers with Eventually {

  override given patienceConfig: PatienceConfig = PatienceConfig(timeout = Span(10, Seconds))

  private val module = UUID.fromString("00895144-30e4-4bd2-b800-bb706686d950")

  private def git(dir: Path, args: String*): Unit =
    Process(Seq("git", "-c", "user.name=test", "-c", "user.email=test@localhost") ++ args, dir.toFile)
      .!!(ProcessLogger(_ => ()))

  "GitCLI" should {
    "serialize updates, but read single modules while an update waits for the remote" in {
      val root = Files.createTempDirectory("git-cli")
      try {
        val remote  = Files.createDirectory(root.resolve("remote"))
        val local   = root.resolve("local")
        val fetches = Files.createFile(root.resolve("fetches"))
        val answer  = root.resolve("answer")
        val content = Files.readString(Path.of("test/parsing/res/module1.md"))

        def commit(title: String): Unit = {
          Files.writeString(remote.resolve(s"$module.md"), content.replace("title: Algorithmik", s"title: $title"))
          git(remote, "add", ".")
          git(remote, "commit", "-m", title)
        }

        git(remote, "init", "-b", "preview")
        commit("Old")
        git(root, "clone", remote.toString, local.toString)
        commit("New")
        // The remote only answers a fetch once the file `answer` exists, or fails after 20 seconds
        val uploadPack = Files.writeString(
          root.resolve("upload-pack"),
          s"""echo fetch >> '$fetches'
             |for _ in $$(seq 200); do
             |  [ -e '$answer' ] && exec git upload-pack "$$@"
             |  sleep 0.1
             |done
             |exit 1
             |""".stripMargin
        )
        git(local, "config", "remote.origin.uploadpack", s"sh '$uploadPack'")

        val preview     = Branch("preview")
        val cli         = GitCLI(GitCliConfig(local), GitRepositoryConfig(Branch("main"), preview, "", ""))
        val all         = Future(blocking(cli.getAllModulesFromPreview().get))
        lazy val update = Future(blocking(cli.updatePreviewBranch()))
        try {
          eventually(Files.readAllLines(fetches).size shouldBe 1)
          update

          Await.result(Future(blocking(cli.getFromPreview(module).get)), 5.seconds).title shouldBe "Old"
          Thread.sleep(300)
          Files.readAllLines(fetches).size shouldBe 1

          Files.createFile(answer)
          Await.result(all, 10.seconds)._2.map(_._1.metadata.title) shouldBe Vector("New")
          Await.result(update, 10.seconds) shouldBe 0
          Files.readAllLines(fetches).size shouldBe 2
          cli.getFromPreview(module).get.title shouldBe "New"
        } finally {
          if Files.notExists(answer) then Files.createFile(answer)
          Await.ready(all.zip(update), 30.seconds)
        }
      } finally root.deleteDirectory()
    }
  }
}
