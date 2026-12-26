package printing

package object latex {

  /**
   * Escapes all characters with a special meaning in LaTeX, so that `str` is printed literally and runs no commands. This
   * includes `"`, which starts a shorthand in the German babel package.
   */
  def escape(str: String) = {
    val buf = new StringBuilder(str.length)
    str.foreach {
      case '\\'                                          => buf.append("\\textbackslash{}")
      case '~'                                           => buf.append("\\textasciitilde{}")
      case '^'                                           => buf.append("\\textasciicircum{}")
      case '"'                                           => buf.append("\\textquotedbl{}")
      case c @ ('_' | '&' | '%' | '#' | '$' | '{' | '}') => buf.append('\\').append(c)
      case c                                             => buf.append(c)
    }
    buf.result()
  }
}
