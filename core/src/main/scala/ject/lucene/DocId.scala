package ject.lucene

/** Document ids are `"<source>/<id within that dictionary>"`, where source
  * names the dictionary the entry was imported from ("jmdict", "kaikki",
  * "daijisen", ...).
  *
  * Several dictionaries share an index, so an importer has to be able to find
  * its own entries to replace them. Carrying the source in the id rather than
  * in a field of its own keeps that free: the id is stored and indexed already.
  */
object DocId {

  val separator: Char = '/'

  def apply(source: String, id: String): String = s"$source$separator$id"

  /** The dictionary an id belongs to. */
  def sourceOf(docId: String): String = docId.takeWhile(_ != separator)

  /** Matches every id belonging to `source`. */
  def prefixOf(source: String): String = s"$source$separator"
}
