package ject.examples

import zio.*

object ImportAllMain extends ZIOAppDefault {

  def run: Task[Unit] =
    // Each chain writes to its own index directory, so the chains run in parallel. Within a chain the
    // importers share one directory (data/lucene/word-en or word-ja) and must run in order.
    KanjidicMain.run
      .zipPar(WordNetMain.run *> KaikkiMain.run)
      .zipPar(JMDictMain.run *> YomichanMain.run *> KrDictMain.run)
      .unit

}
