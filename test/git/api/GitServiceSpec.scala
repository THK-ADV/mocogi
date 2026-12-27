package git.api

import java.time.LocalDate

import scala.concurrent.duration.*
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

import git.*
import helper.GitHttpFixture
import org.mockito.Mockito.*
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import play.api.libs.json.Json

final class GitServiceSpec extends AnyFunSuite with Matchers {
  private given ExecutionContext = ExecutionContext.parasitic
  private val config             = GitRepositoryConfig(Branch("main"), Branch("preview"), "modules", "companions")

  private def await[A](future: Future[A]): A = Await.result(future, 5.seconds)

  test("tree pagination follows only next links, authenticates every request and preserves file order") {
    val http  = new GitHttpFixture
    val tree  = s"${http.projectUrl}/repository/tree"
    val next  = s"$tree?page=2&path=modules&per_page=100&ref=main"
    val first = http.respond(
      tree,
      200,
      Json.arr(Json.obj("path" -> "a.md"), Json.obj("path" -> "b.md")),
      Some(s"""<$tree?page=1>; rel="first", <$next>; rel="next", <$next>; rel="last"""")
    )
    val last = http.respond(
      next,
      200,
      Json.arr(Json.obj("path" -> "c.md")),
      Some(s"""<$tree>; rel="prev", <$tree>; rel="first", <$next>; rel="last"""")
    )
    val repository = new GitRepositoryService(http.client, http.config, config, summon[ExecutionContext])

    await(repository.listModuleFiles(config.mainBranch)).map(_.value) shouldBe List("a.md", "b.md", "c.md")
    verify(first).withHttpHeaders("PRIVATE-TOKEN" -> http.config.accessToken)
    verify(last).withHttpHeaders("PRIVATE-TOKEN"  -> http.config.accessToken)
    verify(last).get()
  }

  test("a failed follow-up request fails the entire listing with the GitLab error") {
    val http = new GitHttpFixture
    val url  = s"${http.projectUrl}/repository/branches"
    val next = s"$url?page=2"
    http.respond(url, 200, Json.arr(Json.obj("name" -> "first")), Some(s"""<$next>; rel="next""""))
    http.respond(next, 503, Json.obj("message" -> "service unavailable"))
    val branches = new GitBranchService(http.client, http.config, config, summon[ExecutionContext])

    val error = intercept[GitApiException](await(branches.listModuleBranches()))
    error.statusCode shouldBe 503
    error.getMessage should include("service unavailable")
  }

  test("history downloads oldest pages first and retains the order within each page") {
    val http               = new GitHttpFixture
    val url                = s"${http.projectUrl}/repository/commits"
    val next               = s"$url?page=2"
    def commit(id: String) = Json.obj("id" -> id, "committed_date" -> "2026-01-01T00:00:00")
    http.respond(url, 200, Json.arr(commit("a"), commit("b")), Some(s"""<$next>; rel="next""""))
    http.respond(next, 200, Json.arr(commit("c"), commit("d")))
    val files    = new GitFileService(http.client, http.config, config, summon[ExecutionContext])
    val path     = GitFilePath("modules/example.md")
    val expected = List("c", "d", "a", "b").map(CommitId(_))
    expected.foreach { id =>
      http.file(s"${http.projectUrl}/repository/files/modules%2Fexample.md/raw?ref=${id.value}", 404, "")
    }
    val commits = new GitCommitService(
      http.client,
      files,
      http.config,
      GitCommitConfig("test@example.com"),
      config,
      summon[ExecutionContext]
    )

    await(commits.getAllVersionsOfFile(path, config.mainBranch, LocalDate.of(2025, 1, 1)))
      .map(_.commitId) shouldBe expected
  }
}
