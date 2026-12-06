package ject.ja.entity

import zio.*
import zio.test.*

object PitchAccentsSpec extends ZIOSpecDefault {

  private def entry(term: String, reading: String, positions: Int*): PitchAccentEntry =
    PitchAccentEntry(term, reading, Chunk.fromIterable(positions))

  def spec: Spec[TestEnvironment & Scope, Any] =
    suite("PitchAccents")(
      test("puts the accent the most dictionaries agree on first") {
        val accents = PitchAccents.from(
          Seq(
            (Chunk(entry("日本", "にほん", 3)), 1.0),
            (Chunk(entry("日本", "にほん", 2)), 0.9),
            (Chunk(entry("日本", "にほん", 2)), 0.8)
          )
        )

        assertTrue(accents.find(Seq("日本"), Seq("にほん")) == Seq(PitchAccent("にほん", Chunk(2, 3))))
      },
      test("ranks an accent a dictionary lists first above the alternates it lists after it") {
        val accents = PitchAccents.from(Seq((Chunk(entry("箸", "はし", 1, 2, 0)), 1.0)))

        assertTrue(accents.find(Seq("箸"), Seq("はし")) == Seq(PitchAccent("はし", Chunk(1, 2, 0))))
      },
      test("keeps homographs apart, because they share a reading but not an accent") {
        val accents = PitchAccents.from(
          Seq((Chunk(entry("橋", "はし", 2), entry("箸", "はし", 1)), 1.0))
        )

        assertTrue(
          accents.find(Seq("橋"), Seq("はし")) == Seq(PitchAccent("はし", Chunk(2))),
          accents.find(Seq("箸"), Seq("はし")) == Seq(PitchAccent("はし", Chunk(1)))
        )
      },
      test("matches a katakana reading against the hiragana one a dictionary records") {
        val accents = PitchAccents.from(Seq((Chunk(entry("珈琲", "こーひー", 3)), 1.0)))

        assertTrue(accents.find(Seq("珈琲"), Seq("コーヒー")) == Seq(PitchAccent("コーヒー", Chunk(3))))
      },
      test("looks an entry written only in kana up by its reading") {
        val accents = PitchAccents.from(Seq((Chunk(entry("ありがとう", "ありがとう", 2)), 1.0)))

        assertTrue(accents.find(Seq.empty, Seq("ありがとう")) == Seq(PitchAccent("ありがとう", Chunk(2))))
      },
      test("does not fall back to the reading for an entry written in kanji") {
        // 箸 and 橋 share a reading, so an accent found under the bare reading could belong to either.
        val accents = PitchAccents.from(Seq((Chunk(entry("はし", "はし", 0)), 1.0)))

        assertTrue(accents.find(Seq("橋"), Seq("はし")).isEmpty)
      },
      test("survives a round trip through its stored form") {
        val accent = PitchAccent("たべる", Chunk(2, 3))

        assertTrue(PitchAccent.parse(accent.render).contains(accent))
      }
    )
}
