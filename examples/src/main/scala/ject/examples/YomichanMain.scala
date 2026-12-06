package ject.examples

import ject.ja.docs.WordDoc
import ject.ja.entity.Frequencies
import ject.ja.lucene.field.WordField
import ject.ja.lucene.WordWriter
import ject.ja.JapaneseText
import ject.lucene.DocId
import ject.tools.yomichan.{PitchAccentIO, Sanitizer, TermBankIO, TermMetaBankIO, YomichanIO}
import ject.utils.IOExtensions.*
import ject.utils.NumericExtensions.LongExtension
import zio.*
import zio.Console.printLine

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

object YomichanMain extends ZIOAppDefault {

  val dryRun: Boolean = false

  /** How long a downloaded dictionary is reused before it's fetched again. */
  val maxAge: Duration = 180.days

  /** `download`, when there is one, fetches the dictionary into the directory
    * it's given. The commercial dictionaries have none and have to be put in
    * `data/dictionary` by hand.
    */
  final case class DictionaryInfo(
      name: String,
      priority: Double,
      shouldSanitize: Boolean,
      download: Option[Path => Task[Any]] = None
  )

  def run: Task[Unit] = {
    val dictionaries = Seq(
      DictionaryInfo("sanseido", 0.8, shouldSanitize = true),
      DictionaryInfo("koujien", 0.7, shouldSanitize = true),
      DictionaryInfo("daijisen", 0.6, shouldSanitize = true),
      DictionaryInfo(
        "pixiv-light",
        0.5,
        shouldSanitize = true,
        download = Some(YomichanIO.downloadLatestRelease("MarvNC/pixiv-yomitan", "PixivLight"))
      )
    )

    for {
      entries <- TermMetaBankIO.loadFrequencies(Paths.get("data/dictionary/bccwj-luw")).runCollect
      frequencies = Frequencies(entries.groupBy(_.term).map { case (k, v) =>
                      k -> v.map(_.toFrequencyEntry)
                    })
      pitchAccents <- PitchAccentIO.loadAll(Paths.get("data/dictionary"))
      _            <- ZIO.foreachDiscard(dictionaries) { dictionary =>
             val targetPath = Paths.get(s"data/dictionary/${dictionary.name}")

             val importDictionary = for {
               _ <- printLine(s"Starting to index dictionary: ${dictionary.name}")
               luceneDirectory = Paths.get("data/lucene/word-ja")
               (timeTaken, totalDocs) <-
                 ZIO.scoped {
                   for {
                     index <- WordWriter.make(luceneDirectory)
                     _     <- index.deleteSource(WordField.Id, dictionary.name)
                     count <- TermBankIO
                                .load(targetPath)
                                .filter(_.term.nonEmpty)
                                .zipWithIndex
                                .map { case (e, i) =>
                                  val sanitizedDefinitions =
                                    if (dictionary.shouldSanitize)
                                      e.definitions.headOption match {
                                        case Some(a) =>
                                          val lines = Sanitizer
                                            .sanitizeForDictionary(dictionary.name)(a.asText)
                                            .linesIterator
                                            .toVector

                                          if (lines.length > 1)
                                            (lines
                                              .drop(if (dictionary.name.startsWith("pixiv")) 0 else 1)
                                              .mkString("\n")
                                              .trim +: e.definitions.tail.map(_.asText))
                                              .map(_.trim)
                                              .filter(_.nonEmpty)
                                          else
                                            lines

                                        case None =>
                                          Vector.empty
                                      }
                                    else
                                      e.definitions.map(_.asText)

                                  val kanjiTerms = Seq(e.term).filter(_.exists(JapaneseText.isKanji))
                                  val readingTerms = e.reading.toSeq
                                  val frequencyEntry = frequencies.find(kanjiTerms, readingTerms)

                                  WordDoc(
                                    id = DocId(dictionary.name, (i + 1).toString),
                                    kanjiTerms = kanjiTerms,
                                    readingTerms = readingTerms,
                                    definitions = sanitizedDefinitions,
                                    tags = e.termTags ++ e.definitionTags,
                                    partsOfSpeech = e.inflection,
                                    priority = dictionary.priority,
                                    frequency = frequencyEntry.frequency,
                                    pitchAccents = pitchAccents.find(kanjiTerms, readingTerms)
                                  )
                                }
                                // TODO: Add support for 子 links
                                .filterNot(_.tags.contains("子"))
                                .grouped(100)
                                .mapZIO { entries =>
                                  index.addBulk(entries*).unless(dryRun).as(entries)
                                }
                                .flattenChunks
                                .zipWithIndex
                                .mapZIO { case (_, n) =>
                                  printLine(s"Imported ${n.groupSeparated} entries...")
                                    .when(n > 0 && n % 10_000 == 0)
                                    .as(n)
                                }
                                .runLast
                                .map(_.getOrElse(0L))
                   } yield count
                 }.timed
               _ <-
                 printLine(
                   s"Indexed ${totalDocs.groupSeparated} entries (completed in ${timeTaken.render}) (dryRun: ${dryRun})"
                 )
               _ <- printLine(s"Index directory is located at ${luceneDirectory.toFile.getCanonicalPath}")
             } yield ()

             for {
               _ <- ZIO.foreachDiscard(dictionary.download) { download =>
                      targetPath.downloadIfStale(maxAge)(download)
                    }
               // The dictionaries with no download are ones you supply yourself, so treat a missing one
               // as "not installed" rather than failing the import (and, through ImportAllMain, every
               // other dictionary along with it).
               _ <- ZIO.ifZIO(ZIO.attemptBlocking(Files.isDirectory(targetPath)))(
                      onTrue = importDictionary,
                      onFalse = printLine(s"Skipping dictionary ${dictionary.name}: $targetPath not found")
                    )
             } yield ()
           }
    } yield ()
  }

}
