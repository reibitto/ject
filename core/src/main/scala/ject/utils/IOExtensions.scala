package ject.utils

import zio.*
import zio.Console.printLine

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.Comparator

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
      .acquireReleaseWith(
        ZIO.succeed(destination.resolveSibling(s"${destination.getFileName}.part"))
      )(deleteRecursively(_).ignore) { partial =>
        // Clear anything a run that was killed outright left behind, which its release never got to.
        deleteRecursively(partial) *>
          download(partial) *>
          replace(partial, destination)
      }
      .unit

  private def replace(source: Path, destination: Path): Task[Unit] =
    ZIO.attemptBlocking {
      // Files.move won't replace a directory that has anything in it. Clearing the old copy first is
      // safe here and only here, since the replacement has already downloaded in full.
      if (Files.isDirectory(destination)) {
        deleteRecursivelyBlocking(destination)
      }

      Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING)
    }.unit

  private def deleteRecursively(path: Path): Task[Unit] =
    ZIO.attemptBlocking(deleteRecursivelyBlocking(path))

  private def deleteRecursivelyBlocking(path: Path): Unit =
    if (Files.exists(path)) {
      val paths = Files.walk(path)

      // Sorting materializes the walk, so nothing is deleted while the directory is still being
      // traversed, and reverse order puts each directory after everything inside it.
      try
        paths.sorted(Comparator.reverseOrder[Path]()).forEach { path =>
          Files.deleteIfExists(path)
          ()
        }
      finally paths.close()
    }
}
