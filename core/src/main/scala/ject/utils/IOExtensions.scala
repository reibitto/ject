package ject.utils

import zio.*
import zio.Console.printLine

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.Comparator
import java.util.UUID

object IOExtensions {

  implicit class PathExtension(val self: Path) extends AnyVal {

    def ensureDirectoryExists(): Task[Unit] = ZIO.attemptBlocking {
      Option(self.getParent).foreach { directory =>
        Files.createDirectories(directory)
      }
    }

    /** Writes this path using `download`, unless a copy younger than `maxAge`
      * is already on disk. Repeated imports then reuse what was fetched last
      * time instead of downloading it again, while a copy old enough to have
      * fallen behind the upstream release is refreshed.
      *
      * `download` is handed a temporary path to write to, which replaces this
      * one only once it finishes. So an interrupted or failed download can't
      * leave a half-written dictionary behind, and can't destroy a good copy
      * that's merely gone stale: if refreshing fails and a copy is already
      * there, that copy is kept and the import carries on with it.
      *
      * Works both for a single file and for a whole directory, as a Yomichan
      * dictionary is.
      */
    def downloadIfStale(maxAge: Duration)(download: Path => Task[Any]): Task[Unit] =
      for {
        _   <- ensureDirectoryExists()
        age <- IOExtensions.ageOf(self)
        _   <- age match {
               case None =>
                 IOExtensions.downloadAtomically(self, download)

               case Some(age) if age > maxAge =>
                 printLine(s"$self is ${age.toDays} days old (max ${maxAge.toDays}), downloading it again") *>
                   IOExtensions.downloadAtomically(self, download).catchAll { error =>
                     printLine(s"Could not refresh $self ($error); using the copy already on disk")
                   }

               case Some(age) =>
                 printLine(s"Reusing $self, downloaded ${age.toDays} days ago")
             }
      } yield ()
  }

  /** How long ago `path` was last written, or `None` if it isn't there. */
  private def ageOf(path: Path): Task[Option[Duration]] =
    ZIO.attemptBlocking {
      Option.when(Files.exists(path)) {
        Duration.fromInterval(Files.getLastModifiedTime(path).toInstant, Instant.now())
      }
    }

  private def downloadAtomically(destination: Path, download: Path => Task[Any]): Task[Unit] =
    ZIO
      .acquireReleaseWith(stagingPathFor(destination))(deleteRecursively(_).ignore) { staging =>
        download(staging) *> install(staging, destination)
      }
      .unit

  /** A staging path of its own for each refresh, so that two imports of the
    * same dictionary can't write over each other's half-finished download, and
    * so a leftover from a run that was killed outright is never mistaken for
    * this one's.
    */
  private def stagingPathFor(destination: Path): UIO[Path] =
    ZIO.succeed(destination.resolveSibling(s"${destination.getFileName}.${UUID.randomUUID()}.part"))

  /** Puts `staging` at `destination`, keeping whatever is already there until
    * the new copy is in place, and putting it back if that fails. The old copy
    * is only deleted once it has been superseded, so a failure here leaves the
    * dictionary exactly as it was rather than with nothing at all.
    */
  private def install(staging: Path, destination: Path): Task[Unit] =
    for {
      backup      <- ZIO.succeed(destination.resolveSibling(s"${destination.getFileName}.${UUID.randomUUID()}.previous"))
      hasPrevious <- ZIO.attemptBlocking(Files.exists(destination))

      // Moving the old copy aside rather than deleting it also sidesteps Files.move refusing to
      // replace a directory that has anything in it, as a Yomichan dictionary does.
      _ <- ZIO.attemptBlocking(Files.move(destination, backup)).when(hasPrevious)
      _ <- ZIO
             .attemptBlocking(Files.move(staging, destination))
             .onError { _ =>
               ZIO
                 .attemptBlocking(Files.move(backup, destination, StandardCopyOption.REPLACE_EXISTING))
                 .when(hasPrevious)
                 .orDie
             }
      _ <- deleteRecursively(backup).when(hasPrevious)
    } yield ()

  private def deleteRecursively(path: Path): Task[Unit] =
    ZIO
      .whenZIO(ZIO.attemptBlocking(Files.exists(path))) {
        ZIO.scoped {
          ZIO.fromAutoCloseable(ZIO.attemptBlocking(Files.walk(path))).flatMap { paths =>
            // Sorting materializes the walk, so nothing is deleted while the directory is still being
            // traversed, and reverse order puts each directory after everything inside it.
            ZIO.attemptBlocking {
              paths.sorted(Comparator.reverseOrder[Path]()).forEach { path =>
                Files.deleteIfExists(path)
                ()
              }
            }
          }
        }
      }
      .unit
}
