package ject.lucene

import ject.lucene.field.LuceneField
import org.apache.lucene.index.IndexWriter
import org.apache.lucene.search.PrefixQuery
import zio.*

trait DocWriter[A] {
  def writer: IndexWriter

  def docEncoder: DocEncoder[A]

  /** Removes everything previously imported from `source`, so re-importing a
    * dictionary replaces its entries rather than adding a second copy of them.
    * Other dictionaries sharing the index are left alone.
    *
    * Matches on the [[DocId]] prefix, which is the source name. Matching whole
    * ids wouldn't work: most importers number entries by their position in the
    * source file, so the same id means a different entry from one release to
    * the next.
    */
  def deleteSource(idField: LuceneField, source: String): Task[Unit] =
    ZIO.attemptBlocking {
      writer.deleteDocuments(new PrefixQuery(idField.term(DocId.prefixOf(source))))
    }.unit

  /** Empties the index. For an index built from a single dictionary, where
    * there's nothing of anyone else's to preserve and no source field to match
    * on.
    */
  def deleteAll: Task[Unit] =
    ZIO.attemptBlocking(writer.deleteAll()).unit

  def add(doc: A): Task[Unit] =
    for {
      document <- docEncoder.encode(doc)
      _        <- ZIO.attemptBlocking(writer.addDocument(document))
    } yield ()

  def addBulk(docs: A*): Task[Unit] = {
    import scala.jdk.CollectionConverters.*

    for {
      documents <- ZIO.foreach(docs) { doc =>
                     docEncoder.encode(doc)
                   }
      _ <- ZIO.attemptBlocking {
             writer.addDocuments(documents.asJava)
           }
    } yield ()
  }
}
