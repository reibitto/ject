package ject.en.lucene

import ject.en.docs.WordDoc
import ject.lucene.LuceneDirectory
import ject.SearchPattern
import zio.*
import zio.test.*

/** End-to-end tests against an in-memory Lucene index built from a small sample
  * dictionary, rather than assuming the WordWriter/WordReader/WordField wiring
  * is correct. Exercises the same code path as production, backed by memory
  * instead of disk.
  */
object WordReaderIntegrationSpec extends ZIOSpecDefault {

  private val sampleEntries: Seq[WordDoc] = Seq(
    WordDoc(
      id = "oewn-aardwolf-n",
      term = "aardwolf",
      alternateForms = Seq("aardwolves"),
      pronunciations = Seq("ˈɑːdˌwʊlf"),
      definitions = Seq("striped hyena of southeast Africa that feeds chiefly on insects"),
      examples = Seq.empty,
      synonyms = Seq("Proteles cristata"),
      partsOfSpeech = Seq("noun"),
      tags = Seq("noun.animal")
    ),
    WordDoc(
      id = "oewn-car-n",
      term = "car",
      alternateForms = Seq("cars"),
      pronunciations = Seq("kɑɹ"),
      definitions = Seq("a motor vehicle with four wheels; usually propelled by an internal combustion engine"),
      examples = Seq("he needs a car to get to work"),
      synonyms = Seq("auto", "automobile", "motorcar"),
      partsOfSpeech = Seq("noun"),
      tags = Seq("noun.artifact")
    ),
    WordDoc(
      id = "oewn-run-v",
      term = "run",
      alternateForms = Seq("ran", "running"),
      pronunciations = Seq("ɹʌn"),
      definitions = Seq("move fast by using one's feet, with one foot off the ground at any given time"),
      examples = Seq("Don't run--you'll be out of breath"),
      synonyms = Seq.empty,
      partsOfSpeech = Seq("verb"),
      tags = Seq("verb.motion")
    ),
    // A multi-word headword, to check that it stays a single term rather than being split on the space.
    WordDoc(
      id = "oewn-a_cappella-r",
      term = "a cappella",
      alternateForms = Seq("a capella"),
      pronunciations = Seq.empty,
      definitions = Seq("without musical accompaniment"),
      examples = Seq("they performed a cappella"),
      synonyms = Seq.empty,
      partsOfSpeech = Seq("adverb"),
      tags = Seq("adv.all")
    )
  )

  private def withSampleIndex[A](f: WordReader => Task[A]): Task[A] =
    ZIO.scoped {
      for {
        // The writer and reader below must share this same instance to see each other's data (see
        // LuceneDirectory.inMemory).
        directory <- LuceneDirectory.inMemory
        _         <- ZIO.scoped(WordWriter.make(directory).flatMap(_.addBulk(sampleEntries*)))
        reader    <- WordReader.make(directory)
        result    <- f(reader)
      } yield result
    }

  private def idsFound(reader: WordReader, query: String): Task[List[String]] =
    reader.search(SearchPattern(query)).runCollect.map(_.toList.map(_.doc.id))

  def spec: Spec[TestEnvironment & Scope, Any] =
    suite("WordReader integration")(
      test("finds an entry by its exact headword") {
        withSampleIndex(idsFound(_, "aardwolf")).map(ids => assertTrue(ids.contains("oewn-aardwolf-n")))
      },
      test("finds an entry by a headword in a different case") {
        withSampleIndex(idsFound(_, "Aardwolf")).map(ids => assertTrue(ids.contains("oewn-aardwolf-n")))
      },
      test("finds an entry by an inflected form") {
        withSampleIndex(idsFound(_, "aardwolves")).map(ids => assertTrue(ids.contains("oewn-aardwolf-n")))
      },
      test("finds an entry by a synonym") {
        withSampleIndex(idsFound(_, "automobile")).map(ids => assertTrue(ids.contains("oewn-car-n")))
      },
      test("finds an entry by words in its definition") {
        withSampleIndex(idsFound(_, "motor vehicle")).map(ids => assertTrue(ids.contains("oewn-car-n")))
      },
      test("finds a multi-word headword, which isn't split on its space") {
        withSampleIndex(idsFound(_, "a cappella")).map(ids => assertTrue(ids.contains("oewn-a_cappella-r")))
      },
      test("finds an entry via a prefix search") {
        withSampleIndex(idsFound(_, "aardw*")).map(ids => assertTrue(ids.contains("oewn-aardwolf-n")))
      },
      test("finds an entry via a wildcard search") {
        withSampleIndex(idsFound(_, "a?rdwolf")).map(ids => assertTrue(ids.contains("oewn-aardwolf-n")))
      },
      test("finds an entry via an exact search") {
        withSampleIndex(idsFound(_, "\"run\"")).map(ids => assertTrue(ids.contains("oewn-run-v")))
      },
      test("ranks the headword match above entries that only mention the word in a definition") {
        withSampleIndex(idsFound(_, "run")).map(ids => assertTrue(ids.headOption.contains("oewn-run-v")))
      },
      test("round-trips every indexed field") {
        withSampleIndex { reader =>
          reader.search(SearchPattern("aardwolf")).runHead.map(_.map(_.doc))
        }.map { doc =>
          assertTrue(doc.contains(sampleEntries.head))
        }
      }
    )
}
