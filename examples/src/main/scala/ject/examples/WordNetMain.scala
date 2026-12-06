package ject.examples

import ject.en.lucene.field.WordField
import ject.en.lucene.WordWriter
import ject.tools.wordnet.WordNetIO
import ject.utils.IOExtensions.*
import ject.utils.NumericExtensions.LongExtension
import zio.*
import zio.Console.printLine

import java.nio.file.Files
import java.nio.file.Paths

/** Builds the English index from Open English WordNet. Shares
  * `data/lucene/word-en` with [[KaikkiMain]], the same way the Japanese
  * dictionaries share `data/lucene/word-ja`.
  */
object WordNetMain extends ZIOAppDefault {

  val dryRun: Boolean = false

  /** WordNet's glosses are hand-curated and more concise than Wiktionary's, so
    * it outranks [[KaikkiMain]] where both define the same word.
    */
  val priority: Double = 1.0

  /** How long the downloaded file is reused before it's fetched again. */
  val maxAge: Duration = 180.days

  def run: Task[Unit] =
    for {
      _ <- printLine(s"Starting to index dictionary: Open English WordNet")
      targetPath = Paths.get(s"data/dictionary/english-wordnet-${WordNetIO.version}.xml")
      _        <- targetPath.downloadIfStale(maxAge)(WordNetIO.download)
      fileTime <- ZIO.attempt(Files.getLastModifiedTime(targetPath))
      _        <- printLine(s"Using Open English WordNet file from $fileTime")
      luceneDirectory = Paths.get("data/lucene/word-en")
      (timeTaken, totalDocs) <- ZIO.scoped {
                                  for {
                                    index <- WordWriter.make(luceneDirectory)
                                    _     <- index.deleteSource(WordField.Id, WordNetIO.source)
                                    count <- WordNetIO
                                               .load(targetPath, priority)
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
      _ <- printLine(s"Indexed ${totalDocs.groupSeparated} entries (completed in ${timeTaken.render})")
      _ <- printLine(s"Index directory is located at ${luceneDirectory.toFile.getCanonicalPath}")
    } yield ()

}
