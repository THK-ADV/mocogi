package printing.latex.snippet

import play.api.i18n.Lang

trait LatexContentSnippet {
  def print(using lang: Lang, builder: StringBuilder): Unit
}
