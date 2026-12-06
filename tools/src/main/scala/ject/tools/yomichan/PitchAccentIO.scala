package ject.tools.yomichan

import io.circe.Json
import ject.ja.entity.PitchAccentEntry
import ject.ja.entity.PitchAccents
import ject.ja.JapaneseText
import zio.*
import zio.stream.ZStream
import zio.Console.printLine

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/** Reads pitch accent data out of Yomitan dictionaries.
  *
  * Two layouts are in circulation and both are handled: the `term_meta_bank_*`
  * "pitch" records that most accent dictionaries ship, and full `term_bank_*`
  * dictionaries (NHK's, for one) that bury the accent in the structured content
  * of their definitions.
  */
object PitchAccentIO {

  /** A pitch accent dictionary and how much its ordering counts when the
    * sources disagree. See [[PitchAccents.from]].
    */
  final case class Source(name: String, weight: Double)

  /** The accent dictionaries ject looks for, strongest first. Each is a Yomitan
    * dictionary extracted into `data/dictionary/<name>`; any that's missing is
    * skipped.
    */
  val defaultSources: Seq[Source] = Seq(
    Source("pitch-nhk", 1.0),
    Source("pitch-daijisen", 0.9),
    Source("pitch-accent-dictionary", 0.8)
  )

  /** Loads and merges every source found under `baseDirectory`. */
  def loadAll(baseDirectory: Path, sources: Seq[Source] = defaultSources): Task[PitchAccents] =
    ZIO
      .foreach(sources) { source =>
        val directory = baseDirectory.resolve(source.name)

        ZIO.ifZIO(ZIO.attemptBlocking(Files.isDirectory(directory)))(
          onTrue = for {
            entries <- load(directory).runCollect
            _       <- printLine(s"Loaded ${entries.size} pitch accent entries from ${source.name}")
          } yield Some((entries, source.weight)),
          onFalse = printLine(s"Skipping pitch accent dictionary ${source.name}: $directory not found").as(None)
        )
      }
      .map(sources => PitchAccents.from(sources.flatten))

  /** Every accent record in `dictionaryDirectory`, whichever layout it uses. */
  def load(dictionaryDirectory: Path): ZStream[Any, Throwable, PitchAccentEntry] =
    loadTermMetaBank(dictionaryDirectory) ++ loadTermBank(dictionaryDirectory)

  private def loadTermMetaBank(dictionaryDirectory: Path): ZStream[Any, Throwable, PitchAccentEntry] =
    TermMetaBankIO.loadPitches(dictionaryDirectory).map { pitch =>
      PitchAccentEntry(pitch.term, pitch.reading, pitch.pitches.toChunk.distinct)
    }

  private def loadTermBank(dictionaryDirectory: Path): ZStream[Any, Throwable, PitchAccentEntry] =
    listFiles(dictionaryDirectory, "term_bank_").flatMap { file =>
      ZStream
        .fromIterableZIO(
          for {
            rawJson <- ZIO.attemptBlocking(Files.readString(file, StandardCharsets.UTF_8))
            json    <- ZIO.attemptBlocking(io.circe.parser.parse(rawJson)).absolve
            array   <- ZIO.fromOption(json.asArray).orElseFail(new Exception("Term bank must be an array"))
          } yield array
        )
        .map(_.asArray.getOrElse(Vector.empty))
        .filter(_.length >= 6)
        .map { fields =>
          val term = fields(0).asString.map(_.trim).getOrElse("")
          val reading = fields(1).asString.map(_.trim).filter(_.nonEmpty).getOrElse(term)

          PitchAccentEntry(term, reading, pitchPositions(fields(5)))
        }
        // A headword that's still written in kanji isn't a reading, so there'd be nothing to pair the
        // accent with.
        .filter(e => e.positions.nonEmpty && e.reading.forall(c => !JapaneseText.isKanji(c)))
    }

  /** Matches the single-accent notation, e.g. "[3]". Compound headwords are
    * written "[1・0]", one accent per part, which doesn't describe the word as a
    * whole, so those are left out.
    */
  private val pitchPositionRegex = """^\[(\d+)\]$""".r

  /** The accents of one term bank entry's definitions, in the order the entry
    * lists them.
    *
    * Yomitan marks them with a `pitchPosition` data attribute on the span
    * holding the notation, which is the only part of the structured content
    * that's machine readable.
    */
  private def pitchPositions(definitions: Json): Chunk[Int] = {
    val builder = ChunkBuilder.make[Int]()

    def loop(node: Json): Unit =
      node.asArray match {
        case Some(items) =>
          items.foreach(loop)

        case None =>
          node.asObject.foreach { obj =>
            val isPitchPosition = obj("data").flatMap(_.asObject).flatMap(_("pitchPosition")).nonEmpty

            if (isPitchPosition) {
              obj("content").flatMap(_.asString).map(_.trim).foreach {
                case pitchPositionRegex(position) => position.toIntOption.foreach(builder += _)
                case _                            => ()
              }
            }

            obj("content").foreach(loop)
          }
      }

    loop(definitions)

    builder.result().distinct
  }

  private def listFiles(dictionaryDirectory: Path, prefix: String): ZStream[Any, Throwable, Path] =
    ZStream.blocking {
      ZStream
        .fromJavaStream(Files.list(dictionaryDirectory))
        .filter { f =>
          val filename = f.getFileName.toString

          filename.startsWith(prefix) && filename.endsWith(".json")
        }
    }
}
