package git

import java.time.LocalDateTime
import java.util.UUID

case class ModuleFile(path: GitFilePath, id: UUID, lastModified: LocalDateTime)
