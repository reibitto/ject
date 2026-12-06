package ject.tools.krdict

import ject.ko.docs.WordDoc
import ject.lucene.DocId
import ject.tools.yomichan.TermBankIO
import ject.DefinitionLanguage
import zio.stream.ZStream

import java.nio.file.Path

object KrDictIO {

  def load(dictionaryDirectory: Path, definitionLanguage: DefinitionLanguage): ZStream[Any, Throwable, WordDoc] =
    TermBankIO
      .load(dictionaryDirectory)
      // There are some weird duplicate entries in the source. Detecting that with this rule and filtering them out.
      .filter(_.reading.map(!_.endsWith("]")).getOrElse(true))
      .zipWithIndex
      .map { case (entry, i) =>
        WordDoc(
          id = DocId(dictionaryDirectory.getFileName.toString, (i + 1).toString),
          hangulTerms = Seq(entry.term),
          hanjaTerms = Seq.empty,
          pronunciation = entry.reading.toSeq,
          definitionsEnglish =
            if (definitionLanguage == DefinitionLanguage.English) entry.definitions.map(_.asText) else Seq.empty,
          definitionsJapanese =
            if (definitionLanguage == DefinitionLanguage.Japanese) entry.definitions.map(_.asText) else Seq.empty,
          definitionsKorean =
            if (definitionLanguage == DefinitionLanguage.Korean) entry.definitions.map(_.asText) else Seq.empty,
          tags = entry.termTags ++ entry.definitionTags,
          partsOfSpeech = entry.inflection
        )
      }
}
