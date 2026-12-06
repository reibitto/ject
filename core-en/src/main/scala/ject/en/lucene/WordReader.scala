package ject.en.lucene

import ject.en.docs.WordDoc
import ject.en.lucene.field.WordField
import ject.lucene.field.LuceneField
import ject.lucene.AnalyzerExtensions.*
import ject.lucene.BooleanQueryBuilderExtensions.*
import ject.lucene.LuceneReader
import ject.lucene.ScoredDoc
import ject.SearchPattern
import org.apache.lucene.index.DirectoryReader
import org.apache.lucene.queries.function.FunctionScoreQuery
import org.apache.lucene.queryparser.classic.QueryParser
import org.apache.lucene.search.*
import org.apache.lucene.store.Directory
import org.apache.lucene.util.QueryBuilder
import zio.*
import zio.stream.ZStream

import java.nio.file.Path
import java.util.Locale

/** Unlike the Japanese and Korean readers, there's no script to tell a headword
  * search apart from a definition search here: both sides of an English
  * monolingual dictionary are Latin. So every query searches headwords and
  * definitions together, with headword matches boosted far above definition
  * matches.
  */
final case class WordReader(directory: Directory, reader: DirectoryReader, searcher: IndexSearcher)
    extends LuceneReader[WordDoc] {
  private val builder = new QueryBuilder(WordDoc.docDecoder.analyzer)

  /** QueryParser holds mutable state across a parse and isn't safe to share, so
    * each raw query gets its own rather than one per reader.
    */
  private def queryParser: QueryParser = new QueryParser(LuceneField.none.entryName, WordDoc.docDecoder.analyzer) {
    setAllowLeadingWildcard(true)
  }

  def search(pattern: SearchPattern): ZStream[Any, Throwable, ScoredDoc[WordDoc]] = {
    // `Term`, `AlternateForm` and `Synonym` are indexed as single lowercased terms, and `addTermQuery`
    // builds a raw `TermQuery` that skips analysis, so the query text has to be lowercased to match.
    def exactTerm(text: String): String = text.toLowerCase(Locale.ROOT)

    val booleanQueryTask = ZIO.attempt {
      val booleanQuery = new BooleanQuery.Builder()

      pattern match {
        case SearchPattern.Default(text) =>
          booleanQuery.addTermQuery(WordField.Term, exactTerm(text), BooleanClause.Occur.SHOULD, 100)
          booleanQuery.addTermQuery(WordField.AlternateForm, exactTerm(text), BooleanClause.Occur.SHOULD, 50)
          booleanQuery.addPhraseQuery(builder)(WordField.TermAnalyzed, text, BooleanClause.Occur.SHOULD, 20)
          booleanQuery.addTermQuery(WordField.Synonym, exactTerm(text), BooleanClause.Occur.SHOULD, 10)
          booleanQuery.addPhraseQuery(builder)(WordField.Definition, text, BooleanClause.Occur.SHOULD, 2)
          booleanQuery.addBooleanQuery(builder)(WordField.Definition, text, BooleanClause.Occur.SHOULD)

        case SearchPattern.Exact(text) =>
          booleanQuery.addTermQuery(WordField.Term, exactTerm(text), BooleanClause.Occur.SHOULD, 100)
          booleanQuery.addTermQuery(WordField.AlternateForm, exactTerm(text), BooleanClause.Occur.SHOULD, 50)
          booleanQuery.addPhraseQuery(builder)(WordField.Definition, text, BooleanClause.Occur.SHOULD)

        case SearchPattern.Prefix(text) =>
          booleanQuery.addPrefixQuery(WordField.Term, exactTerm(text), BooleanClause.Occur.SHOULD, 100)
          booleanQuery.addPrefixQuery(WordField.AlternateForm, exactTerm(text), BooleanClause.Occur.SHOULD, 50)

          // Everything but the last token is a whole word already; only the token the user is still
          // typing gets expanded as a prefix.
          val tokens = WordField.Definition.analyzer.tokensFor(text)

          tokens.dropRight(1).foreach { token =>
            booleanQuery.addTermQuery(WordField.Definition, token, BooleanClause.Occur.SHOULD)
          }

          tokens.lastOption.foreach { token =>
            booleanQuery.addPrefixQuery(WordField.Definition, token, BooleanClause.Occur.SHOULD)
          }

          booleanQuery

        case pattern @ SearchPattern.Wildcard(_) =>
          booleanQuery.addWildcardQuery(
            WordField.Term,
            exactTerm(pattern.patternText),
            BooleanClause.Occur.SHOULD,
            100
          )
          booleanQuery.addWildcardQuery(
            WordField.AlternateForm,
            exactTerm(pattern.patternText),
            BooleanClause.Occur.SHOULD,
            50
          )

        case SearchPattern.Raw(text) =>
          booleanQuery.add(queryParser.parse(text), BooleanClause.Occur.SHOULD)
      }
    }

    ZStream.unwrap(
      booleanQueryTask.map { b =>
        // Scales each hit by its source dictionary's priority, so that several dictionaries can share
        // one index without a lower-priority one outranking the preferred source on equal matches.
        search(
          FunctionScoreQuery.boostByValue(
            b.build(),
            DoubleValuesSource.fromDoubleField(WordField.Priority.entryName)
          )
        )
      }
    )
  }
}

object WordReader {

  def make(directory: Path): ZIO[Scope, Throwable, WordReader] =
    LuceneReader.makeReader(directory)(WordReader.apply)

  def make(directory: Directory): ZIO[Scope, Throwable, WordReader] =
    LuceneReader.makeReader(directory)(WordReader.apply)

}
