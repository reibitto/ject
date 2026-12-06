package ject.examples

import ject.ja.lucene.KanjiWriter
import ject.tools.jmdict.KanjidicIO
import ject.tools.jmdict.RadicalIO
import ject.tools.other.KanjiDecompositionIO
import ject.utils.IOExtensions.*
import ject.utils.NumericExtensions.LongExtension
import zio.*
import zio.Console.printLine

import java.nio.file.Paths

object KanjidicMain extends ZIOAppDefault {

  val dryRun: Boolean = false

  /** How long the downloaded file is reused before it's fetched again. */
  val maxAge: Duration = 180.days

  def run: Task[Unit] =
    for {
      _              <- printLine(s"Starting to index dictionary: Kanjidic")
      radicals       <- RadicalIO.load(Paths.get("data/radicals.dat"))
      decompositions <- KanjiDecompositionIO.load(Paths.get("data/kanji-decomposition.tsv"))
      targetPath = Paths.get("data/dictionary/kanjidic.xml")
      _ <- targetPath.downloadIfStale(maxAge)(KanjidicIO.download)
      luceneDirectory = Paths.get("data/lucene/kanji")
      (timeTaken, totalDocs) <- ZIO.scoped {
                                  for {
                                    index <- KanjiWriter.make(luceneDirectory)
                                    // Kanjidic is the only dictionary writing to this index.
                                    _     <- index.deleteAll
                                    count <- KanjidicIO
                                               .load(targetPath, radicals, decompositions)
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
