package ject

import ject.lucene.TextNormalization
import org.apache.lucene.queryparser.flexible.standard.QueryParserUtil

sealed trait SearchPattern {

  /** The search text as the user wrote it (width-folded, and with any quoting
    * stripped). This is what gets matched against indexed terms, so it keeps
    * punctuation intact: a headword like ".22-caliber" is a single indexed
    * term, and escaping it would stop it matching.
    */
  def text: String

  /** The same text written as Lucene query parser syntax, with anything the
    * parser would treat as an operator escaped. Only for queries that actually
    * go through a parser; a `TermQuery` or `PrefixQuery` wants `text`.
    */
  def patternText: String
}

object SearchPattern {

  final case class Default(text: String) extends SearchPattern {
    def patternText: String = QueryParserUtil.escape(text)
  }

  final case class Exact(text: String) extends SearchPattern {
    def patternText: String = s""""${QueryParserUtil.escape(text)}""""
  }

  final case class Prefix(text: String) extends SearchPattern {
    def patternText: String = s"${QueryParserUtil.escape(text)}*"
  }

  final case class Wildcard(text: String) extends SearchPattern {
    def patternText: String = text
  }

  final case class Raw(text: String) extends SearchPattern {
    def patternText: String = s"$text"
  }

  def apply(searchText: String): SearchPattern = {
    import ject.utils.StringExtensions.*

    // Folds full-width digits/letters/punctuation (e.g. "４日" -> "4日", "？" -> "?") to their standard-width
    // equivalents, so search text matches regardless of which width the user (or the dictionary source) used.
    val text = TextNormalization.normalizeWidth(searchText.trim)

    if (text.length >= 2 && text.isSurroundedWith("\""))
      Exact(text.tail.init)
    else if (text.startsWith("\""))
      Exact(text.tail)
    else if (text.length >= 2 && text.isSurroundedWith("`"))
      Raw(text.tail.init)
    else if (text.startsWith("`"))
      Raw(text.tail)
    else if (text.endsWith("*") || text.endsWith("~"))
      Prefix(text.init)
    else if (text.contains("?") || text.contains("*") || text.startsWith("~"))
      Wildcard(text)
    else
      Default(text)
  }
}
