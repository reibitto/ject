package ject.tools.kaikki

import io.circe.{ACursor, Json}
import ject.en.docs.WordDoc
import ject.en.PartOfSpeech
import ject.lucene.DocId
import zio.*
import zio.stream.{ZPipeline, ZSink, ZStream}
import zio.Console.printLine

import java.io.InputStream
import java.net.URI
import java.nio.file.{Files, Path}
import java.util.zip.GZIPInputStream

/** Importer for [[https://kaikki.org kaikki.org]]'s machine-readable English
  * Wiktionary, extracted by
  * [[https://github.com/tatuylonen/wiktextract wiktextract]].
  *
  * This is a far bigger and richer dictionary than
  * [[ject.tools.wordnet.WordNetIO Open English WordNet]] (~1.4M headwords
  * against ~136k, with etymologies, IPA for many more entries, and inflected
  * forms), but the download is ~510MB compressed and the data is CC BY-SA
  * rather than CC BY. It's added to the same index as WordNet, at a lower
  * priority.
  *
  * The file is one JSON object per line, each covering a single (word, part of
  * speech, etymology) triple, so it's streamed a line at a time and never held
  * in memory whole.
  */
object KaikkiIO {

  /** Identifies this dictionary's entries in an index it shares with others. */
  val source: String = "kaikki"

  val downloadUrl: String = "https://kaikki.org/dictionary/English/kaikki.org-dictionary-English.jsonl.gz"

  /** kaikki.org has marked the per-language extraction above as deprecated in
    * favour of the all-languages raw dump. If it does disappear, point
    * `downloadUrl` here instead and keep the `lang_code` filter in `load`,
    * which already discards everything that isn't English.
    */
  val rawDownloadUrl: String = "https://kaikki.org/dictionary/raw-wiktextract-data.jsonl.gz"

  /** Wiktionary's part-of-speech codes, mapped to the names
    * [[ject.tools.wordnet.WordNetIO]] produces so the two dictionaries agree
    * where they overlap. Codes not listed here are already readable (e.g.
    * "prefix", "phrase") and are kept as they are.
    */
  private val partsOfSpeech: Map[String, String] = Map(
    "adj" -> PartOfSpeech.Adjective.entryName,
    "adv" -> PartOfSpeech.Adverb.entryName,
    "noun" -> PartOfSpeech.Noun.entryName,
    "verb" -> PartOfSpeech.Verb.entryName,
    "abbrev" -> "abbreviation",
    "conj" -> "conjunction",
    "det" -> "determiner",
    "intj" -> "interjection",
    "name" -> "proper noun",
    "num" -> "numeral",
    "prep" -> "preposition",
    "prep_phrase" -> "prepositional phrase",
    "pron" -> "pronoun",
    "punct" -> "punctuation"
  )

  /** Inflection tables contribute placeholder rows that aren't real spellings
    * of the word.
    */
  private val nonFormTags: Set[String] = Set("table-tags", "inflection-template")

  /** Downloads the latest extraction. Unlike the other importers this leaves
    * the file gzipped, since extracting it would turn a ~510MB download into
    * ~3.2GB on disk for no gain: `load` decompresses as it streams.
    */
  def download(destination: Path): ZIO[Any, Throwable, Long] =
    ZIO.scoped {
      for {
        url    <- ZIO.attempt(new URI(downloadUrl).toURL)
        _      <- printLine(s"Downloading kaikki.org English Wiktionary to $destination (this is a large file)")
        stream <- ZIO.fromAutoCloseable(ZIO.attemptBlocking(url.openStream()))
        length <- ZStream.fromInputStream(stream, chunkSize = 64 * 1024).run(ZSink.fromPath(destination))
      } yield length
    }

  def load(file: Path, priority: Double): ZStream[Any, Throwable, WordDoc] =
    ZStream.unwrapScoped {
      ZIO
        .fromAutoCloseable(openStream(file))
        .map(ZStream.fromInputStream(_, chunkSize = 64 * 1024))
    }
      .via(ZPipeline.utf8Decode)
      .via(ZPipeline.splitLines)
      .filter(_.nonEmpty)
      .zipWithIndex
      .map { case (line, i) => parseLine(line, i, priority) }
      .collectSome

  private def openStream(file: Path): ZIO[Any, Throwable, InputStream] =
    ZIO.attemptBlocking {
      val stream = Files.newInputStream(file)

      if (file.getFileName.toString.endsWith(".gz")) new GZIPInputStream(stream, 64 * 1024) else stream
    }

  /** Returns `None` for any line that isn't a usable English entry: kaikki
    * mixes in redirect stubs (which carry no `pos` or `senses`), and the
    * all-languages dump carries every other language too.
    */
  private def parseLine(line: String, index: Long, priority: Double): Option[WordDoc] =
    for {
      json <- io.circe.parser.parse(line).toOption
      doc  <- parseEntry(json, index, priority)
    } yield doc

  private def parseEntry(json: Json, index: Long, priority: Double): Option[WordDoc] = {
    val cursor = json.hcursor

    val isEnglish = cursor.get[String]("lang_code").toOption.forall(_ == "en")

    for {
      word <- cursor.get[String]("word").toOption.map(_.trim).filter(_.nonEmpty) if isEnglish
      pos  <- cursor.get[String]("pos").toOption.map(_.trim).filter(_.nonEmpty)
      senses = cursor.downField("senses").values.toSeq.flatten
      // A sense with no gloss carries no definition, so an entry made up entirely of them is a stub.
      definitions = senses.flatMap(sense => strings(sense.hcursor, "glosses").lastOption).distinct
      if definitions.nonEmpty
    } yield WordDoc(
      id = DocId(source, (index + 1).toString),
      term = word,
      alternateForms = alternateForms(cursor, word),
      formOf = formOf(senses, word),
      pronunciations = objectStrings(cursor.downField("sounds"), "ipa").distinct,
      definitions = definitions,
      examples = senses.flatMap(sense => objectStrings(sense.hcursor.downField("examples"), "text")).distinct,
      synonyms = (objectStrings(cursor.downField("synonyms"), "word") ++
        senses.flatMap(sense => objectStrings(sense.hcursor.downField("synonyms"), "word")))
        .filterNot(_ == word)
        .distinct,
      partsOfSpeech = Seq(partsOfSpeech.getOrElse(pos, pos)),
      tags = senses.flatMap(sense => strings(sense.hcursor, "tags") ++ strings(sense.hcursor, "topics")).distinct,
      priority = priority
    )
  }

  /** Only for entries where every defined sense points elsewhere ("ran",
    * "recieve"). A full entry like "run" with one "obsolete form of rin" sense
    * would otherwise send readers to the wrong word.
    */
  private def formOf(senses: Seq[Json], word: String): Seq[String] = {
    val targets = senses
      .filter(sense => strings(sense.hcursor, "glosses").nonEmpty)
      .map { sense =>
        objectStrings(sense.hcursor.downField("alt_of"), "word") ++
          objectStrings(sense.hcursor.downField("form_of"), "word")
      }

    if (targets.nonEmpty && targets.forall(_.nonEmpty)) targets.flatten.filterNot(_ == word).distinct
    else Seq.empty
  }

  private def alternateForms(cursor: ACursor, word: String): Seq[String] =
    cursor
      .downField("forms")
      .values
      .toSeq
      .flatten
      .flatMap { form =>
        val formCursor = form.hcursor
        val tags = strings(formCursor, "tags")

        if (tags.exists(nonFormTags.contains))
          None
        else
          formCursor.get[String]("form").toOption.map(_.trim).filter(_.nonEmpty)
      }
      .filterNot(_ == word)
      .distinct

  /** The string values of `field` across every object in the array `cursor`
    * points at, skipping entries that don't have it.
    */
  private def objectStrings(cursor: ACursor, field: String): Seq[String] =
    cursor.values.toSeq.flatten.flatMap(_.hcursor.get[String](field).toOption.map(_.trim).filter(_.nonEmpty))

  private def strings(cursor: ACursor, field: String): Seq[String] =
    cursor.get[Vector[String]](field).toOption.toSeq.flatten.map(_.trim).filter(_.nonEmpty)
}
