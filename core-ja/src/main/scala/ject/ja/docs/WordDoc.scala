package ject.ja.docs

import ject.ja.entity.PitchAccent
import ject.ja.lucene.field.WordField
import ject.ja.text.{Inflection, WordSearchStrategy, WordType}
import ject.lucene.{DocDecoder, DocEncoder, DocId}
import ject.lucene.field.LuceneField
import org.apache.lucene.analysis.Analyzer
import org.apache.lucene.document.*
import zio.*

final case class WordDoc(
    id: String,
    kanjiTerms: Seq[String],
    readingTerms: Seq[String],
    definitions: Seq[String],
    tags: Seq[String],
    partsOfSpeech: Seq[String],
    priority: Double,
    frequency: Int,
    pitchAccents: Seq[PitchAccent] = Seq.empty
) {

  /** The dictionary this entry was imported from, carried in its [[DocId]]. */
  def source: String = DocId.sourceOf(id)

  def terms: Seq[String] = kanjiTerms ++ readingTerms

  def render: String = {
    val terms = (kanjiTerms ++ readingTerms).mkString(" ")
    s"$terms: ${definitions.mkString("; ")}"
  }
}

object WordDoc {

  implicit val docDecoder: DocDecoder[WordDoc] = new DocDecoder[WordDoc] {
    val analyzer: Analyzer = LuceneField.perFieldAnalyzer(WordField.values)

    def decode(document: Document): WordDoc =
      WordDoc(
        id = document.get(WordField.Id.entryName),
        kanjiTerms = document.getValues(WordField.KanjiTerm.entryName).toIndexedSeq,
        readingTerms = document.getValues(WordField.ReadingTerm.entryName).toIndexedSeq,
        definitions = document.getValues(WordField.Definition.entryName).toIndexedSeq,
        tags = document.getValues(WordField.Tags.entryName).toIndexedSeq,
        partsOfSpeech = document.getValues(WordField.PartOfSpeech.entryName).toIndexedSeq,
        priority = document.get(WordField.Priority.entryName).toDouble,
        frequency = document.get(WordField.Frequency.entryName).toInt,
        pitchAccents = document.getValues(WordField.PitchAccent.entryName).toIndexedSeq.flatMap(PitchAccent.parse)
      )
  }

  // Norms are omitted because relevance for these fields comes entirely from WordReader's per-clause
  // BoostQuery weights. Otherwise BM25 field-length penalties would punish an entry for bundling several
  // alternate kanji/readings into one doc, which can outweigh the dictionary-priority boost.
  private val exactMatchStoredType: FieldType = {
    val ft = new FieldType(TextField.TYPE_STORED)
    ft.setOmitNorms(true)
    ft.freeze()
    ft
  }

  private val exactMatchNotStoredType: FieldType = {
    val ft = new FieldType(TextField.TYPE_NOT_STORED)
    ft.setOmitNorms(true)
    ft.freeze()
    ft
  }

  def docEncoder(strategy: WordSearchStrategy): DocEncoder[WordDoc] = (a: WordDoc) =>
    for {
      doc <- ZIO.attempt {
               val doc = new Document()

               doc.add(new StringField(WordField.Id.entryName, a.id, Field.Store.YES))

               // TextField, not StringField, so the field's width/kana-normalizing analyzer actually runs.
               // KeywordTokenizer still guarantees one term per value, preserving exact-match semantics.
               a.kanjiTerms.foreach { value =>
                 doc.add(new Field(WordField.KanjiTerm.entryName, value, exactMatchStoredType))
                 doc.add(new TextField(WordField.KanjiTermAnalyzed.entryName, value, Field.Store.NO))
               }

               a.readingTerms.foreach { value =>
                 doc.add(new Field(WordField.ReadingTerm.entryName, value, exactMatchStoredType))
                 doc.add(new TextField(WordField.ReadingTermAnalyzed.entryName, value, Field.Store.NO))
               }

               a.definitions.foreach { value =>
                 doc.add(new TextField(WordField.Definition.entryName, value, Field.Store.YES))
                 doc.add(new TextField(WordField.DefinitionOther.entryName, value, Field.Store.NO))
               }

               a.tags.foreach { value =>
                 doc.add(new StringField(WordField.Tags.entryName, value, Field.Store.YES))
               }

               a.partsOfSpeech.foreach { value =>
                 doc.add(new StringField(WordField.PartOfSpeech.entryName, value, Field.Store.YES))
               }

               doc.add(new StoredField(WordField.Priority.entryName, a.priority))
               doc.add(new DoubleDocValuesField(WordField.Priority.entryName, a.priority))

               doc.add(new StoredField(WordField.Frequency.entryName, a.frequency))
               doc.add(new NumericDocValuesField(WordField.Frequency.entryName, a.frequency))

               // Stored only: pitch accents are shown alongside a result, never searched on.
               a.pitchAccents.foreach { value =>
                 doc.add(new StoredField(WordField.PitchAccent.entryName, value.render))
               }

               doc
             }
      _ <- indexInflections(a, doc).when(strategy == WordSearchStrategy.IndexInflections)
    } yield doc

  private def indexInflections(d: WordDoc, document: Document): Task[Unit] = {
    // TextField, not StringField, so the field's kana-normalizing analyzer runs at index time (see
    // WordField). The analyzer folds katakana to hiragana, so only one form of each inflection is indexed.
    def indexTerms(terms: Seq[String], field: WordField, wordType: WordType): Task[Unit] = {
      val allInflections = terms.flatMap { value =>
        Inflection.inflectAll(value, wordType).flatMap {
          case (_, Right(chunk)) => chunk.toChunk
          case _                 => Chunk.empty
        }
      }.distinct

      ZIO.foreachDiscard(allInflections) { value =>
        ZIO.attempt {
          document.add(new Field(field.entryName, value, exactMatchNotStoredType))
        }
      }
    }

    val wordTypeOpt =
      if (d.partsOfSpeech.contains("adj-i"))
        Some(WordType.AdjectiveI)
      else if (d.partsOfSpeech.contains("v1"))
        Some(WordType.VerbIchidan)
      else if (d.partsOfSpeech.exists(_.startsWith("v5k-s")))
        Some(WordType.VerbIku)
      else if (d.partsOfSpeech.exists(_.startsWith("v5")))
        Some(WordType.VerbGodan)
      else if (d.partsOfSpeech.contains("vs") || d.partsOfSpeech.contains("vs-s") || d.partsOfSpeech.contains("vs-i"))
        Some(WordType.VerbSuru)
      else
        None

    ZIO.foreachDiscard(wordTypeOpt) { wordType =>
      for {
        _ <- indexTerms(d.kanjiTerms, WordField.KanjiTermInflected, wordType)
        _ <- indexTerms(d.readingTerms, WordField.ReadingTermInflected, wordType)
      } yield ()
    }
  }
}
