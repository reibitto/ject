package ject.examples

import ject.en.lucene.field.WordField
import ject.en.lucene.WordWriter
import ject.tools.kaikki.KaikkiIO
import ject.utils.IOExtensions.*
import ject.utils.NumericExtensions.LongExtension
import zio.*
import zio.Console.printLine

import java.nio.file.Files
import java.nio.file.Paths

/** Adds kaikki.org's Wiktionary extraction to the English index.
  *
  * The download is ~510MB against WordNet's 11MB, and the data is CC BY-SA
  * rather than CC BY. It writes to the same `data/lucene/word-en` as
  * [[WordNetMain]] (and runs after it in `ImportAllMain`), so the index covers
  * Wiktionary's much larger vocabulary while still preferring WordNet's glosses
  * for the words both define.
  */
object KaikkiMain extends ZIOAppDefault {

  val dryRun: Boolean = false

  /** Below [[WordNetMain]]'s, so WordNet's tighter glosses win where the two
    * overlap, while Wiktionary still supplies everything WordNet lacks.
    */
  val priority: Double = 0.8

  /** How long the downloaded file is reused before it's fetched again. */
  val maxAge: Duration = 180.days

  def run: Task[Unit] =
    for {
      _ <- printLine(s"Starting to index dictionary: kaikki.org English Wiktionary")
      targetPath = Paths.get("data/dictionary/kaikki.org-dictionary-English.jsonl.gz")
      _        <- targetPath.downloadIfStale(maxAge)(KaikkiIO.download)
      fileTime <- ZIO.attempt(Files.getLastModifiedTime(targetPath))
      _        <- printLine(s"Using kaikki.org file from $fileTime")
      luceneDirectory = Paths.get("data/lucene/word-en")
      (timeTaken, totalDocs) <- ZIO.scoped {
                                  for {
                                    index <- WordWriter.make(luceneDirectory)
                                    _     <- index.deleteSource(WordField.Id, KaikkiIO.source)
                                    count <- KaikkiIO
                                               .load(targetPath, priority)
                                               .grouped(100)
                                               .mapZIO { entries =>
                                                 index.addBulk(entries*).unless(dryRun).as(entries)
                                               }
                                               .flattenChunks
                                               .zipWithIndex
                                               .mapZIO { case (_, n) =>
                                                 printLine(s"Imported ${n.groupSeparated} entries...")
                                                   .when(n > 0 && n % 100_000 == 0)
                                                   .as(n)
                                               }
                                               .runLast
                                               .map(_.getOrElse(0L))
                                  } yield count
                                }.timed
      _ <- printLine(s"Indexed ${totalDocs.groupSeparated} entries (completed in ${timeTaken.render})")
      _ <- printLine(s"Index directory is located at ${luceneDirectory.toFile.getCanonicalPath}")
    } yield ()

}
