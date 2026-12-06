package ject.utils

import ject.utils.IOExtensions.*
import zio.*
import zio.test.*

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

object IOExtensionsSpec extends ZIOSpecDefault {

  private val cached = "cached contents"
  private val fresh = "freshly downloaded"

  private def withTempDirectory[A](f: Path => Task[A]): Task[A] =
    ZIO.acquireReleaseWith(ZIO.attemptBlocking(Files.createTempDirectory("ject-io-spec"))) { directory =>
      ZIO.attemptBlocking {
        Files.walk(directory).sorted(java.util.Comparator.reverseOrder()).forEach(Files.deleteIfExists(_))
      }.ignore
    }(f)

  private def write(path: Path, contents: String): Task[Unit] =
    ZIO.attemptBlocking(Files.write(path, contents.getBytes(StandardCharsets.UTF_8))).unit

  private def read(path: Path): Task[String] =
    ZIO.attemptBlocking(new String(Files.readAllBytes(path), StandardCharsets.UTF_8))

  private def age(path: Path, by: Duration): Task[Unit] =
    ZIO.attemptBlocking {
      Files.setLastModifiedTime(
        path,
        java.nio.file.attribute.FileTime.from(java.time.Instant.now().minusMillis(by.toMillis))
      )
    }.unit

  /** Records whether the download ran, so tests can tell "reused" from
    * "downloaded again" rather than inferring it from contents alone.
    */
  private def countingDownload(ref: Ref[Int], contents: String): Path => Task[Any] =
    destination => ref.update(_ + 1) *> write(destination, contents)

  def spec: Spec[TestEnvironment & Scope, Any] =
    suite("downloadIfStale")(
      test("downloads when the file isn't there yet") {
        withTempDirectory { directory =>
          val target = directory.resolve("dictionary.xml")

          for {
            downloads <- Ref.make(0)
            _         <- target.downloadIfStale(30.days)(countingDownload(downloads, fresh))
            contents  <- read(target)
            count     <- downloads.get
          } yield assertTrue(contents == fresh, count == 1)
        }
      },
      test("reuses a file that's still within maxAge, without downloading") {
        withTempDirectory { directory =>
          val target = directory.resolve("dictionary.xml")

          for {
            downloads <- Ref.make(0)
            _         <- write(target, cached)
            _         <- age(target, 5.days)
            _         <- target.downloadIfStale(30.days)(countingDownload(downloads, fresh))
            contents  <- read(target)
            count     <- downloads.get
          } yield assertTrue(contents == cached, count == 0)
        }
      },
      test("downloads again once the file is older than maxAge") {
        withTempDirectory { directory =>
          val target = directory.resolve("dictionary.xml")

          for {
            downloads <- Ref.make(0)
            _         <- write(target, cached)
            _         <- age(target, 45.days)
            _         <- target.downloadIfStale(30.days)(countingDownload(downloads, fresh))
            contents  <- read(target)
            count     <- downloads.get
          } yield assertTrue(contents == fresh, count == 1)
        }
      },
      test("keeps the stale copy when refreshing it fails, rather than failing the import") {
        withTempDirectory { directory =>
          val target = directory.resolve("dictionary.xml")

          for {
            _ <- write(target, cached)
            _ <- age(target, 45.days)
            // Mirrors the server returning a 503 partway through a refresh.
            _ <- target.downloadIfStale(30.days) { destination =>
                   write(destination, "truncated") *> ZIO.fail(new Exception("503"))
                 }
            contents <- read(target)
          } yield assertTrue(contents == cached)
        }
      },
      test("replaces a cached directory, as a Yomichan dictionary is, not just a file") {
        withTempDirectory { directory =>
          val target = directory.resolve("dictionary")

          for {
            _ <- ZIO.attemptBlocking(Files.createDirectories(target))
            _ <- write(target.resolve("term_bank_1.json"), cached)
            _ <- write(target.resolve("stale_only.json"), cached)
            _ <- age(target, 200.days)
            _ <- target.downloadIfStale(180.days) { destination =>
                   ZIO.attemptBlocking(Files.createDirectories(destination)) *>
                     write(destination.resolve("term_bank_1.json"), fresh)
                 }
            contents <- read(target.resolve("term_bank_1.json"))
            // The old directory is replaced outright rather than merged into, so files that are no
            // longer in the new release don't linger.
            leftover <- ZIO.attemptBlocking(Files.exists(target.resolve("stale_only.json")))
          } yield assertTrue(contents == fresh, !leftover)
        }
      },
      test("keeps a cached directory intact when refreshing it fails") {
        withTempDirectory { directory =>
          val target = directory.resolve("dictionary")

          for {
            _ <- ZIO.attemptBlocking(Files.createDirectories(target))
            _ <- write(target.resolve("term_bank_1.json"), cached)
            _ <- age(target, 200.days)
            _ <- target.downloadIfStale(180.days) { destination =>
                   ZIO.attemptBlocking(Files.createDirectories(destination)) *>
                     write(destination.resolve("term_bank_1.json"), "truncated") *>
                     ZIO.fail(new Exception("503"))
                 }
            contents <- read(target.resolve("term_bank_1.json"))
          } yield assertTrue(contents == cached)
        }
      },
      test("keeps the cached directory when installing the replacement fails") {
        withTempDirectory { directory =>
          val target = directory.resolve("dictionary")

          for {
            _ <- ZIO.attemptBlocking(Files.createDirectories(target))
            _ <- write(target.resolve("term_bank_1.json"), cached)
            _ <- age(target, 200.days)
            // The download itself succeeds; the swap into place is what fails. Moving the staged copy
            // out from under it is a portable way to make that step throw. The old copy still has to
            // survive, since it's the only one left that works.
            _ <- target.downloadIfStale(180.days) { destination =>
                   ZIO.attemptBlocking(Files.createDirectories(destination)) *>
                     write(destination.resolve("term_bank_1.json"), fresh) *>
                     ZIO.attemptBlocking(Files.move(destination, destination.resolveSibling("moved-away")))
                 }
            contents <- read(target.resolve("term_bank_1.json"))
          } yield assertTrue(contents == cached)
        }
      },
      test("stages each refresh under its own path, so concurrent refreshes don't collide") {
        withTempDirectory { directory =>
          val target = directory.resolve("dictionary.xml")

          for {
            staged <- Ref.make(List.empty[String])
            run = target.downloadIfStale(Duration.Zero) { destination =>
                    staged.update(destination.getFileName.toString :: _) *> write(destination, fresh)
                  }
            _     <- write(target, cached)
            _     <- run
            _     <- run
            paths <- staged.get
          } yield assertTrue(paths.size == 2, paths.distinct.size == 2)
        }
      },
      test("leaves no partial file behind when the first download fails") {
        withTempDirectory { directory =>
          val target = directory.resolve("dictionary.xml")

          for {
            result <- target
                        .downloadIfStale(30.days) { destination =>
                          write(destination, "truncated") *> ZIO.fail(new Exception("503"))
                        }
                        .either
            leftovers <- ZIO.scoped {
                           ZIO
                             .fromAutoCloseable(ZIO.attemptBlocking(Files.list(directory)))
                             .flatMap(stream => ZIO.attemptBlocking(stream.toArray.map(_.toString).toList))
                         }
          } yield assertTrue(result.isLeft, leftovers.isEmpty)
        }
      }
    )
}
