package cli

import java.nio.file.Path

import ops.ConfigurationOps.nonEmptyString
import play.api.Configuration

final case class GitCliConfig(modulesDir: Path)

object GitCliConfig {
  def load(configuration: Configuration): GitCliConfig =
    GitCliConfig(Path.of(configuration.nonEmptyString("git.localGitFolderPath")))
}
