package ject.en.lucene

import org.apache.lucene.analysis.core.{KeywordTokenizer, LowerCaseFilter}
import org.apache.lucene.analysis.Analyzer

object EnglishAnalyzers {

  /** Treats its whole input as a single term, lowercased. Use this for
    * exact-match term fields so that "Dog" and "dog" are the same term, while
    * multi-word headwords like "a cappella" stay one term.
    *
    * Requires a `TextField`; `StringField` is never tokenized and would ignore
    * the analyzer.
    */
  val keywordLowercase: Analyzer = new Analyzer {
    override def createComponents(fieldName: String): Analyzer.TokenStreamComponents = {
      val tokenizer = new KeywordTokenizer()
      new Analyzer.TokenStreamComponents(tokenizer, new LowerCaseFilter(tokenizer))
    }
  }
}
