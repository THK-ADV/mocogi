package printing.yaml

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

import models.ModuleProtocol
import parsing.metadata.VersionScheme
import printer.Printer
import printer.Printer.newline
import printer.PrintingError

@Singleton
final class ModuleYamlPrinter @Inject() (
    private val metadataProtocolPrinter: MetadataYamlPrinter
) {

  def print(moduleId: UUID, protocol: ModuleProtocol): Either[PrintingError, String] =
    printer
      .print((moduleId, protocol), new StringBuilder())
      .map(_.toString())

  private def printer: Printer[(UUID, ModuleProtocol)] =
    metadataProtocolPrinter
      .printer(VersionScheme.default)
      .skip(newline)
      .zip(ContentMarkdownPrinter.printer)
      .contraMapSuccess(a => ((a._1, a._2.metadata), (a._2.deContent, a._2.enContent)))
}
