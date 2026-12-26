package git.api

import ops.ConfigurationOps.nonEmptyString
import play.api.Configuration

final case class GitApiConfig(accessToken: String, baseUrl: String, projectId: Int)

object GitApiConfig {
  def load(configuration: Configuration): GitApiConfig =
    GitApiConfig(
      accessToken = configuration.nonEmptyString("git.accessToken"),
      baseUrl = configuration.nonEmptyString("git.baseUrl"),
      projectId = configuration.get[Int]("git.projectId")
    )
}
