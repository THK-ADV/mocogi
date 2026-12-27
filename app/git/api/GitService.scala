package git.api

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.control.NonFatal

import git.GitFilePath
import play.api.libs.json.JsValue
import play.api.libs.ws.WSClient
import play.api.libs.ws.WSRequest
import play.api.libs.ws.WSResponse
import play.mvc.Http.Status

private[api] trait GitService {
  protected def ws: WSClient
  protected def apiConfig: GitApiConfig
  protected implicit def ctx: ExecutionContext

  protected def projectsUrl() = s"${apiConfig.baseUrl}/projects/${apiConfig.projectId}"

  protected def repositoryUrl() = s"${projectsUrl()}/repository"

  /** An authenticated request to the GitLab API. */
  protected def request(url: String): WSRequest =
    ws.url(url).withHttpHeaders("PRIVATE-TOKEN" -> apiConfig.accessToken)

  extension (response: Future[WSResponse]) {

    /** Fails with a [[GitApiException]] unless GitLab answered with one of the `expected` statuses. */
    protected def expect(expected: Int*): Future[WSResponse] =
      response.map { r =>
        if !expected.contains(r.status) then throw parseErrorMessage(r)
        r
      }
  }

  /** Decodes each page before requesting the next, preserving page boundaries and response order. */
  protected def getPages[A](page: WSRequest)(decode: JsValue => A): Future[List[A]] =
    page.get().expect(Status.OK).flatMap { r =>
      val items = decode(r.json)
      r.header("Link").flatMap(GitService.nextLink.findFirstMatchIn(_)) match {
        case Some(link) => getPages(request(link.group(1)))(decode).map(items :: _)
        case None       => Future.successful(List(items))
      }
    }

  private def parseErrorMessage(res: WSResponse): GitApiException = {
    val message =
      try (res.json \ "message").asOpt[String].getOrElse(res.body)
      catch { case NonFatal(_) => res.body }
    val detail = message.replaceAll("\\s+", " ").trim.take(512)
    new GitApiException(res.status, if detail.nonEmpty then detail else res.statusText)
  }

  protected def urlEncoded(path: GitFilePath) = URLEncoder.encode(path.value, StandardCharsets.UTF_8)
}

private[api] object GitService {
  private val nextLink = """<([^>]+)>;\s*rel="next"""".r
}
