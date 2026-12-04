package parsing.metadata

import java.util.UUID

import parser.Parser
import parser.Parser.prefix
import parser.Parser.prefixTo
import parser.Parser.rest
import parser.ParserOps.P0
import parsing.multipleValueParser
import parsing.uuidParser

@deprecated(
  "Parses the obsolete taught_with key, which modules may still carry. Its value is discarded, since courses model modules taught together."
)
object ModuleTaughtWithParser {
  def key          = "taught_with"
  def modulePrefix = "module."

  private[parsing] def parser: Parser[List[UUID]] =
    multipleValueParser(
      key,
      prefix(modulePrefix)
        .take(prefixTo("\n").or(rest))
        .flatMap(uuidParser)
    )
}
