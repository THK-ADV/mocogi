package cli

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import scala.sys.process.Process
import scala.sys.process.ProcessLogger
import scala.util.Try

import git.Branch
import git.GitRepositoryConfig
import models.MetadataProtocol
import models.ModuleProtocol
import ops.bimap
import ops.FileOps.getFilesOfDirectory
import parser.ParsingError
import parsing.RawModuleParser
import play.api.Logging

/** Reads and synchronizes the local module repository's preview branch. */
@Singleton
final class GitCLI @Inject() (config: GitCliConfig, repositoryConfig: GitRepositoryConfig) extends Logging {

  val previewBranch: Branch = repositoryConfig.previewBranch

  /** Guards the files of the checkout. Updates are serialized by `this`, so that readers don't wait for the network. */
  private val checkout = new Object

  /** Allows no other update until all module files have been read, so that they belong to the same revision. */
  def getAllModulesFromPreview(): Try[(Vector[(ParsingError, String)], Vector[(ModuleProtocol, LocalDate)])] =
    Try(synchronized {
      if updatePreviewBranch() != 0 then
        throw new IllegalStateException(s"Could not update Git preview branch ${previewBranch.value}")

      config.modulesDir
        .getFilesOfDirectory(_.getFileName.toString.endsWith(".md")) { (f: Path) =>
          val lastModified = Files
            .getLastModifiedTime(f)
            .toInstant
            .atZone(java.time.ZoneId.systemDefault())
            .toLocalDate
          val content = Files.readString(f)
          RawModuleParser.parser.parse(content)._1.bimap(_ -> f.getFileName.toString, _ -> lastModified)
        }
        .partitionMap(identity)
    })

  /**
   * Retrieves [[MetadataProtocol]] by parsing the module from the preview branch of the Git repository.
   */
  def getFromPreview(module: UUID): Try[MetadataProtocol] =
    for {
      fileContent <- Try(checkout.synchronized(Files.readString(config.modulesDir.resolve(s"$module.md"))))
      (_, module) <- RawModuleParser.metadataParser.parse(fileContent)._1.toTry
    } yield module

  /** Resets the local preview branch to its remote revision and returns the Git exit code. */
  def updatePreviewBranch(): Int =
    synchronized {
      def git(args: String*) = Process("git" +: args, config.modulesDir.toFile)
      val branch             = previewBranch.value
      val log                = ProcessLogger(logger.debug(_))
      val fetched            = git("fetch", "origin", branch).!(log)
      if fetched != 0 then fetched
      else checkout.synchronized((git("switch", branch) #&& git("reset", "--hard", s"origin/$branch")).!(log))
    }
}
