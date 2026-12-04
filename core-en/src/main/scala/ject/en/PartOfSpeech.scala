package ject.en

import enumeratum.{Enum, EnumEntry}
import enumeratum.EnumEntry.Hyphencase

/** The parts of speech used by WordNet-style English dictionaries. The
  * `entryName` is what gets indexed and shown; `code` is the single-letter form
  * the WN-LMF source files use.
  */
sealed abstract class PartOfSpeech(val code: String) extends EnumEntry with Hyphencase

object PartOfSpeech extends Enum[PartOfSpeech] {
  case object Noun extends PartOfSpeech("n")
  case object Verb extends PartOfSpeech("v")
  case object Adjective extends PartOfSpeech("a")

  /** An adjective that only has meaning relative to the head of its synset,
    * e.g. "dry" in the "arid" cluster. WN-LMF keeps it distinct from `a`.
    */
  case object AdjectiveSatellite extends PartOfSpeech("s")

  case object Adverb extends PartOfSpeech("r")

  val values: IndexedSeq[PartOfSpeech] = findValues

  private val byCode: Map[String, PartOfSpeech] = values.map(p => p.code -> p).toMap

  def fromCode(code: String): Option[PartOfSpeech] = byCode.get(code)
}
