package ject.examples

import ject.en.lucene.WordWriter
import ject.tools.wordnet.WordNetIO
import ject.utils.IOExtensions.*
import ject.utils.NumericExtensions.LongExtension
import zio.*
import zio.Console.printLine

import java.nio.file.Files
import java.nio.file.Paths

/** Builds the default English index, from Open English WordNet. See
  * [[KaikkiMain]] for the larger Wiktionary-derived alternative, which writes
  * to its own index directory.
  */
object WordNetMain extends ZIOAppDefault {

  val dryRun: Boolean = false

  def run: Task[Unit] =
    for {
      _ <- printLine(s"Starting to index dictionary: Open English WordNet")
      targetPath = Paths.get(s"data/dictionary/english-wordnet-${WordNetIO.Version}.xml")
      _ <- targetPath.ensureDirectoryExists()
      _ <- ZIO.unless(targetPath.toFile.exists()) {
             WordNetIO.download(targetPath)
           }
      fileTime <- ZIO.attempt(Files.getLastModifiedTime(targetPath))
      _        <- printLine(s"Using Open English WordNet file from $fileTime")
      luceneDirectory = Paths.get("data/lucene/word-en")
      (timeTaken, totalDocs) <- ZIO.scoped {
                                  for {
                                    index <- WordWriter.make(luceneDirectory)
                                    count <- WordNetIO
                                               .load(targetPath)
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
