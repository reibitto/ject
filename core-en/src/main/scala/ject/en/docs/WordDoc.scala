package ject.en.docs

import ject.en.lucene.field.WordField
import ject.lucene.{DocDecoder, DocEncoder, DocId}
import ject.lucene.field.LuceneField
import org.apache.lucene.analysis.Analyzer
import org.apache.lucene.document.{Document, DoubleDocValuesField, Field, StoredField, StringField, TextField}
import zio.*

/** @param formOf
  *   Headwords this entry is a variant, misspelling or inflection of (e.g.
  *   "recieve" -> "receive", "ran" -> "run"), so a reader can show the main
  *   entry alongside it.
  * @param priority
  *   Scales this entry's search score, so that entries from several
  *   dictionaries can share one index and still be ranked against each other.
  *   Set per source dictionary by the importer, not per entry.
  */
final case class WordDoc(
    id: String,
    term: String,
    alternateForms: Seq[String],
    formOf: Seq[String],
    pronunciations: Seq[String],
    definitions: Seq[String],
    examples: Seq[String],
    synonyms: Seq[String],
    partsOfSpeech: Seq[String],
    tags: Seq[String],
    priority: Double
) {

  /** The dictionary this entry was imported from, carried in its [[DocId]]. */
  def source: String = DocId.sourceOf(id)

  def terms: Seq[String] = term +: alternateForms

  def render: String = {
    val headword = partsOfSpeech.headOption.fold(term)(pos => s"$term ($pos)")

    s"$headword\n${definitions.mkString("\n")}"
  }
}

object WordDoc {

  implicit val docDecoder: DocDecoder[WordDoc] = new DocDecoder[WordDoc] {
    val analyzer: Analyzer = LuceneField.perFieldAnalyzer(WordField.values)

    def decode(document: Document): WordDoc =
      WordDoc(
        id = document.get(WordField.Id.entryName),
        term = document.get(WordField.Term.entryName),
        alternateForms = document.getValues(WordField.AlternateForm.entryName).toIndexedSeq,
        formOf = document.getValues(WordField.FormOf.entryName).toIndexedSeq,
        pronunciations = document.getValues(WordField.Pronunciation.entryName).toIndexedSeq,
        definitions = document.getValues(WordField.Definition.entryName).toIndexedSeq,
        examples = document.getValues(WordField.Example.entryName).toIndexedSeq,
        synonyms = document.getValues(WordField.Synonym.entryName).toIndexedSeq,
        partsOfSpeech = document.getValues(WordField.PartOfSpeech.entryName).toIndexedSeq,
        tags = document.getValues(WordField.Tags.entryName).toIndexedSeq,
        priority = document.get(WordField.Priority.entryName).toDouble
      )
  }

  val docEncoder: DocEncoder[WordDoc] = (a: WordDoc) =>
    ZIO.attempt {
      val doc = new Document()

      doc.add(new StringField(WordField.Id.entryName, a.id, Field.Store.YES))

      // TextField, not StringField, so the field's lowercasing analyzer actually runs.
      // KeywordTokenizer still guarantees one term per value, preserving exact-match semantics.
      doc.add(new TextField(WordField.Term.entryName, a.term, Field.Store.YES))
      doc.add(new TextField(WordField.TermAnalyzed.entryName, a.term, Field.Store.NO))

      a.alternateForms.foreach { value =>
        doc.add(new TextField(WordField.AlternateForm.entryName, value, Field.Store.YES))
        doc.add(new TextField(WordField.TermAnalyzed.entryName, value, Field.Store.NO))
      }

      a.formOf.foreach { value =>
        doc.add(new TextField(WordField.FormOf.entryName, value, Field.Store.YES))
      }

      a.synonyms.foreach { value =>
        doc.add(new TextField(WordField.Synonym.entryName, value, Field.Store.YES))
      }

      a.pronunciations.foreach { value =>
        doc.add(new StringField(WordField.Pronunciation.entryName, value, Field.Store.YES))
      }

      a.definitions.foreach { value =>
        doc.add(new TextField(WordField.Definition.entryName, value, Field.Store.YES))
        doc.add(new TextField(WordField.DefinitionOther.entryName, value, Field.Store.NO))
      }

      a.examples.foreach { value =>
        doc.add(new TextField(WordField.Example.entryName, value, Field.Store.YES))
      }

      a.partsOfSpeech.foreach { value =>
        doc.add(new StringField(WordField.PartOfSpeech.entryName, value, Field.Store.YES))
      }

      a.tags.foreach { value =>
        doc.add(new StringField(WordField.Tags.entryName, value, Field.Store.YES))
      }

      // Stored so it survives a decode round trip, and as doc values so the reader can score by it.
      doc.add(new StoredField(WordField.Priority.entryName, a.priority))
      doc.add(new DoubleDocValuesField(WordField.Priority.entryName, a.priority))

      doc
    }
}
