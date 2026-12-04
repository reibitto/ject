package ject.examples

import ject.en.lucene.WordWriter
import ject.tools.kaikki.KaikkiIO
import ject.utils.IOExtensions.*
import ject.utils.NumericExtensions.LongExtension
import zio.*
import zio.Console.printLine

import java.nio.file.Files
import java.nio.file.Paths

/** Builds an English index from kaikki.org's Wiktionary extraction.
  *
  * This is the opt-in alternative to [[WordNetMain]], which is what
  * `ImportAllMain` runs: far smaller to download, and CC BY rather than CC
  * BY-SA. The two write to separate index directories, so you can build both
  * and have whatever reads the index point at the one you want. Both are
  * `ject.en.lucene.WordReader` indexes, so nothing else has to change.
  */
object KaikkiMain extends ZIOAppDefault {

  val dryRun: Boolean = false

  def run: Task[Unit] =
    for {
      _ <- printLine(s"Starting to index dictionary: kaikki.org English Wiktionary")
      targetPath = Paths.get("data/dictionary/kaikki.org-dictionary-English.jsonl.gz")
      _ <- targetPath.ensureDirectoryExists()
      _ <- ZIO.unless(targetPath.toFile.exists()) {
             KaikkiIO.download(targetPath)
           }
      fileTime <- ZIO.attempt(Files.getLastModifiedTime(targetPath))
      _        <- printLine(s"Using kaikki.org file from $fileTime")
      luceneDirectory = Paths.get("data/lucene/word-en-wiktionary")
      (timeTaken, totalDocs) <- ZIO.scoped {
                                  for {
                                    index <- WordWriter.make(luceneDirectory)
                                    count <- KaikkiIO
                                               .load(targetPath)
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
