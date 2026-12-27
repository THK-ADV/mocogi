package parsing.types

import play.api.libs.json.Format
import play.api.libs.json.Json

case class ModuleContent(
    learningOutcome: String,
    content: String,
    teachingAndLearningMethods: String,
    recommendedReading: String,
    particularities: String
) {
  def normalized(): ModuleContent =
    ModuleContent(
      learningOutcome.trim,
      content.trim,
      teachingAndLearningMethods.trim,
      recommendedReading.trim,
      particularities.trim
    )
}

object ModuleContent {
  given Format[ModuleContent] = Json.format
}
