package ject.tools.wordnet

import ject.en.docs.WordDoc
import ject.en.PartOfSpeech
import ject.lucene.DocId
import zio.*
import zio.stream.{ZSink, ZStream}
import zio.Console.printLine

import java.net.URI
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import javax.xml.stream.{XMLInputFactory, XMLStreamConstants, XMLStreamReader}
import scala.collection.mutable

/** Importer for [[https://en-word.net Open English WordNet]], distributed as a
  * single WN-LMF 1.3 XML file under CC BY 4.0.
  *
  * The file holds every `LexicalEntry` first and every `Synset` afterwards, and
  * a lexical entry's definitions live on the synsets its senses point at. So
  * the import reads the file twice: once to collect the synsets (and the
  * headword of every entry, which is what synset membership is expressed in),
  * then again to stream out one document per entry.
  */
object WordNetIO {

  /** The latest edition is cut once a year, at year end. Bumping this is the
    * only change a new edition needs.
    */
  val Version: String = "2025"

  /** Identifies this dictionary's entries in an index it shares with others. */
  val Source: String = "oewn"

  private val downloadUrl: String = s"https://en-word.net/downloads/english-wordnet-$Version.xml.gz"

  private lazy val inputFactory: XMLInputFactory = {
    val factory = XMLInputFactory.newInstance()

    // The file's DOCTYPE points at an external DTD that adds nothing we read, and fetching or
    // expanding it would only open the parser up to external entity attacks.
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false)
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    factory.setProperty(XMLInputFactory.IS_COALESCING, true)
    factory
  }

  /** Downloads the latest Open English WordNet file and extracts it. */
  def download(destination: Path): ZIO[Any, Throwable, Long] =
    ZIO.scoped {
      for {
        url    <- ZIO.attempt(new URI(downloadUrl).toURL)
        _      <- printLine(s"Downloading and extracting Open English WordNet $Version to $destination")
        stream <- ZIO.fromAutoCloseable(ZIO.attemptBlocking(new GZIPInputStream(url.openStream())))
        length <- ZStream.fromInputStream(stream).run(ZSink.fromPath(destination))
      } yield length
    }

  def load(file: Path, priority: Double): ZStream[Any, Throwable, WordDoc] =
    ZStream
      .fromZIO(ZIO.attemptBlocking(readIndex(file)))
      .flatMap { index =>
        ZStream.fromIteratorScoped(
          withReader(file).map(entryIterator(_, index, priority))
        )
      }

  private def withReader(file: Path): ZIO[Scope, Throwable, XMLStreamReader] =
    for {
      stream <- ZIO.fromAutoCloseable(ZIO.attemptBlocking(java.nio.file.Files.newInputStream(file)))
      reader <- ZIO.acquireRelease(ZIO.attemptBlocking(inputFactory.createXMLStreamReader(stream)))(r =>
                  ZIO.attempt(r.close()).orDie
                )
    } yield reader

  final private case class Synset(
      definitions: Seq[String],
      examples: Seq[String],
      members: Seq[String],
      lexfile: String
  )

  /** The headword of every lexical entry, keyed by entry id, plus every synset
    * keyed by synset id.
    */
  final private case class Index(headwords: Map[String, String], synsets: Map[String, Synset])

  private def readIndex(file: Path): Index = {
    val stream = java.nio.file.Files.newInputStream(file)
    val reader = inputFactory.createXMLStreamReader(stream)

    val headwords = mutable.HashMap.empty[String, String]
    val synsets = mutable.HashMap.empty[String, Synset]

    var entryId = ""
    var synsetId = ""
    var members = Array.empty[String]
    var lexfile = ""
    val definitions = mutable.ArrayBuffer.empty[String]
    val examples = mutable.ArrayBuffer.empty[String]

    try
      while (reader.hasNext)
        reader.next() match {
          case XMLStreamConstants.START_ELEMENT =>
            reader.getLocalName match {
              case "LexicalEntry" =>
                entryId = attribute(reader, "id")

              case "Lemma" =>
                headwords.update(entryId, attribute(reader, "writtenForm"))

              case "Synset" =>
                synsetId = attribute(reader, "id")
                members = attribute(reader, "members").split(' ').filter(_.nonEmpty)
                lexfile = attribute(reader, "lexfile")
                definitions.clear()
                examples.clear()

              case "Definition" =>
                definitions += reader.getElementText.trim

              case "Example" =>
                examples += reader.getElementText.trim

              case _ => ()
            }

          case XMLStreamConstants.END_ELEMENT if reader.getLocalName == "Synset" =>
            synsets.update(
              synsetId,
              Synset(definitions.toIndexedSeq, examples.toIndexedSeq, members.toIndexedSeq, lexfile)
            )

          case _ => ()
        }
    finally {
      reader.close()
      stream.close()
    }

    Index(headwords.toMap, synsets.toMap)
  }

  private def entryIterator(reader: XMLStreamReader, index: Index, priority: Double): Iterator[WordDoc] =
    new Iterator[WordDoc] {
      private var nextDoc: Option[WordDoc] = None
      private var exhausted = false

      def hasNext: Boolean = {
        if (nextDoc.isEmpty && !exhausted) {
          nextDoc = readNext()

          if (nextDoc.isEmpty) exhausted = true
        }

        nextDoc.isDefined
      }

      def next(): WordDoc =
        if (hasNext) {
          val doc = nextDoc.get
          nextDoc = None
          doc
        } else {
          throw new NoSuchElementException("No more WordNet entries")
        }

      private def readNext(): Option[WordDoc] = {
        var entryId = ""
        var term = ""
        var partOfSpeech = ""
        val forms = mutable.ArrayBuffer.empty[String]
        val pronunciations = mutable.ArrayBuffer.empty[String]
        val senseSynsetIds = mutable.ArrayBuffer.empty[String]
        var result: Option[WordDoc] = None

        while (result.isEmpty && reader.hasNext)
          reader.next() match {
            case XMLStreamConstants.START_ELEMENT =>
              reader.getLocalName match {
                case "LexicalEntry" =>
                  entryId = attribute(reader, "id")
                  forms.clear()
                  pronunciations.clear()
                  senseSynsetIds.clear()

                case "Lemma" =>
                  term = attribute(reader, "writtenForm")
                  partOfSpeech = attribute(reader, "partOfSpeech")

                case "Pronunciation" =>
                  val value = reader.getElementText.trim
                  if (value.nonEmpty) pronunciations += value

                case "Form" =>
                  forms += attribute(reader, "writtenForm")

                case "Sense" =>
                  senseSynsetIds += attribute(reader, "synset")

                case _ => ()
              }

            case XMLStreamConstants.END_ELEMENT if reader.getLocalName == "LexicalEntry" =>
              val synsets = senseSynsetIds.distinct.flatMap(index.synsets.get)

              // Synset membership is recorded as entry ids, so resolve them back to headwords and drop
              // this entry's own, which isn't a synonym of itself.
              val synonyms = synsets
                .flatMap(_.members)
                .filterNot(_ == entryId)
                .flatMap(index.headwords.get)
                .distinct
                .filterNot(_ == term)

              result = Some(
                WordDoc(
                  // Entry ids are already prefixed with the lexicon name ("oewn-aardwolf-n"), which
                  // DocId would otherwise repeat.
                  id = DocId(Source, entryId.stripPrefix(s"$Source-")),
                  term = term,
                  alternateForms = forms.distinct.toIndexedSeq,
                  formOf = Seq.empty,
                  pronunciations = pronunciations.distinct.toIndexedSeq,
                  definitions = synsets.flatMap(_.definitions).distinct.toIndexedSeq,
                  examples = synsets.flatMap(_.examples).distinct.toIndexedSeq,
                  synonyms = synonyms.toIndexedSeq,
                  partsOfSpeech = PartOfSpeech.fromCode(partOfSpeech).map(_.entryName).toIndexedSeq,
                  tags = synsets.map(_.lexfile).filter(_.nonEmpty).distinct.toIndexedSeq,
                  priority = priority
                )
              )

            case _ => ()
          }

        result
      }
    }

  private def attribute(reader: XMLStreamReader, name: String): String =
    Option(reader.getAttributeValue(null, name)).getOrElse("")
}
