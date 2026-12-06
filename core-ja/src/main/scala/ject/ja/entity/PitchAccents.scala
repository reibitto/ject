package ject.ja.entity

import ject.ja.JapaneseText
import zio.*

/** The pitch accent of a single reading, as the drop position (the mora after
  * which the pitch falls), where 0 means heiban (no drop).
  *
  * A reading can have more than one accepted accent. `positions` lists them
  * most common first.
  */
final case class PitchAccent(reading: String, positions: Chunk[Int]) {

  /** Encoded for storage in a single Lucene field value. Readings are kana, so
    * ':' and ',' can't appear in one.
    */
  def render: String = s"$reading:${positions.mkString(",")}"
}

object PitchAccent {

  def parse(value: String): Option[PitchAccent] =
    value.split(':') match {
      case Array(reading, positions) if reading.nonEmpty =>
        NonEmptyChunk
          .fromIterableOption(positions.split(',').toSeq.flatMap(_.toIntOption))
          .map(p => PitchAccent(reading, p.toChunk))

      case _ =>
        None
    }
}

/** One dictionary's accent record for one term/reading pair. */
final case class PitchAccentEntry(term: String, reading: String, positions: Chunk[Int])

/** Pitch accents merged from every source dictionary, keyed by term and
  * reading. The term is part of the key because homographs such as 橋/箸 (はし)
  * share a reading but not an accent.
  */
final case class PitchAccents(data: Map[(String, String), PitchAccent]) {

  /** The accents for each of `readings`, in the order given.
    *
    * `terms` are the entry's kanji forms. An entry written in kanji is only
    * looked up by those forms, never by its reading alone: falling back to the
    * reading would hand homographs the merged accents of every word that shares
    * it.
    */
  def find(terms: Seq[String], readings: Seq[String]): Seq[PitchAccent] = {
    val keys = if (terms.nonEmpty) terms else readings

    readings.flatMap { reading =>
      val normalized = JapaneseText.toHiragana(reading)

      // Reported back under the reading the caller asked with, not the hiragana form it's keyed by.
      keys.iterator.flatMap(term => data.get((term, normalized))).nextOption().map(_.copy(reading = reading))
    }
  }
}

object PitchAccents {
  def empty: PitchAccents = PitchAccents(Map.empty)

  /** Merges the accents of several dictionaries into one lookup.
    *
    * Each source carries a weight, and within a source the accents of an entry
    * are already ordered most common first. An accent scores `weight / (rank +
    * 1)` in every source that lists it, so an accent several dictionaries agree
    * on, or one they each put first, ends up in front.
    *
    * @param sources
    *   each dictionary's entries paired with its weight.
    */
  def from(sources: Seq[(Chunk[PitchAccentEntry], Double)]): PitchAccents = {
    val scores = collection.mutable.Map.empty[(String, String), collection.mutable.Map[Int, Double]]

    sources.foreach { case (entries, weight) =>
      entries.foreach { entry =>
        if (entry.term.nonEmpty && entry.reading.nonEmpty && entry.positions.nonEmpty) {
          val key = (entry.term, JapaneseText.toHiragana(entry.reading))
          val byPosition = scores.getOrElseUpdate(key, collection.mutable.Map.empty)

          entry.positions.distinct.zipWithIndex.foreach { case (position, rank) =>
            byPosition.updateWith(position) { current =>
              Some(current.getOrElse(0.0) + weight / (rank + 1))
            }
          }
        }
      }
    }

    PitchAccents(
      scores.view.map { case (key @ (_, reading), byPosition) =>
        // Ties (an accent only one dictionary lists, and only once) fall back to the lower position so
        // the ordering stays deterministic across runs.
        val positions = Chunk.fromIterable(byPosition.toSeq.sortBy { case (position, score) =>
          (-score, position)
        }.map(_._1))

        key -> PitchAccent(reading, positions)
      }.toMap
    )
  }
}
