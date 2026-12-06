package ject.en.lucene.field

import enumeratum.Enum
import ject.en.lucene.EnglishAnalyzers
import ject.lucene.field.LuceneField
import ject.lucene.Analyzers
import org.apache.lucene.analysis.Analyzer

sealed abstract class WordField(val analyzer: Analyzer) extends LuceneField

object WordField extends Enum[WordField] {
  case object Id extends WordField(Analyzers.standard)

  /** The headword as a single lowercased term, for exact matches. */
  case object Term extends WordField(EnglishAnalyzers.keywordLowercase)

  /** The headword stemmed and tokenized, so "running" finds "run" and "ice
    * cream" finds "ice creams".
    */
  case object TermAnalyzed extends WordField(Analyzers.english)

  /** Inflected and variant spellings, e.g. "aardwolves", "calibre". */
  case object AlternateForm extends WordField(EnglishAnalyzers.keywordLowercase)

  /** Headwords this entry is a variant, misspelling or inflection of. See
    * [[ject.en.docs.WordDoc.formOf]].
    */
  case object FormOf extends WordField(EnglishAnalyzers.keywordLowercase)

  /** Other members of the same sense group, so a search for "automobile" can
    * surface "car".
    */
  case object Synonym extends WordField(EnglishAnalyzers.keywordLowercase)

  case object Pronunciation extends WordField(Analyzers.standard)

  case object Definition extends WordField(Analyzers.english)
  case object DefinitionOther extends WordField(Analyzers.standard)

  case object Example extends WordField(Analyzers.english)

  case object PartOfSpeech extends WordField(Analyzers.standard)

  case object Tags extends WordField(Analyzers.standard)

  /** How much to favour this entry's source dictionary. See
    * [[ject.en.docs.WordDoc.priority]].
    */
  case object Priority extends WordField(Analyzers.standard)

  val values: IndexedSeq[WordField] = findValues
}
