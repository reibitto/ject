package ject.tools.yomichan

import zio.*
import zio.stream.{ZSink, ZStream}
import zio.Console.printLine

import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, StandardCopyOption}
import java.util.zip.ZipFile

/** Downloads Yomitan/Yomichan dictionaries that are published as GitHub release
  * assets, such as [[https://github.com/MarvNC/pixiv-yomitan pixiv-yomitan]].
  *
  * The commercial dictionaries (sanseido, koujien, daijisen) can't be fetched
  * this way and still have to be supplied by hand.
  */
object YomichanIO {

  /** Identifies the client to GitHub, which rejects API requests that don't
    * send a User-Agent.
    */
  private val userAgent: String = "ject"

  /** Downloads the newest release asset of `repository` ("owner/name") whose
    * file name starts with `assetPrefix` and ends in ".zip", and extracts it
    * into `destination`.
    *
    * Releases of these dictionaries are tagged by build date, so the asset name
    * changes daily and has to be resolved through the API rather than
    * hardcoded.
    */
  def downloadLatestRelease(repository: String, assetPrefix: String)(destination: Path): Task[Unit] =
    for {
      asset <- latestReleaseAsset(repository, assetPrefix)
      (name, url) = asset
      _ <- printLine(s"Downloading $name from $repository to $destination")
      _ <- ZIO.scoped {
             for {
               archive <- ZIO.acquireRelease(ZIO.attemptBlocking(Files.createTempFile("yomichan", ".zip"))) { path =>
                            ZIO.attemptBlocking(Files.deleteIfExists(path)).ignore
                          }
               _ <- download(url, archive)
               _ <- extract(archive, destination)
             } yield ()
           }
    } yield ()

  /** The name and download URL of the newest release asset matching
    * `assetPrefix`.
    */
  private def latestReleaseAsset(repository: String, assetPrefix: String): Task[(String, String)] =
    for {
      body <- ZIO.scoped {
                for {
                  stream <- openStream(s"https://api.github.com/repos/$repository/releases/latest")
                  body   <- ZIO.attemptBlocking(new String(stream.readAllBytes(), StandardCharsets.UTF_8))
                } yield body
              }
      json <- ZIO.fromEither(io.circe.parser.parse(body))
      assets = json.hcursor.downField("assets").values.toSeq.flatten
      asset <- ZIO.fromOption {
                 assets.flatMap { asset =>
                   for {
                     name <- asset.hcursor.get[String]("name").toOption
                     url  <- asset.hcursor.get[String]("browser_download_url").toOption
                     if name.startsWith(assetPrefix) && name.endsWith(".zip")
                   } yield (name, url)
                 }.headOption
               }
                 .orElseFail(
                   new Exception(s"No release asset named $assetPrefix*.zip found in $repository")
                 )
    } yield asset

  private def download(url: String, destination: Path): Task[Long] =
    ZIO.scoped {
      for {
        stream <- openStream(url)
        length <- ZStream.fromInputStream(stream, chunkSize = 64 * 1024).run(ZSink.fromPath(destination))
      } yield length
    }

  private def openStream(url: String): ZIO[Scope, Throwable, InputStream] =
    ZIO.fromAutoCloseable {
      ZIO.attemptBlocking {
        val connection = new URI(url).toURL.openConnection().asInstanceOf[HttpURLConnection]

        // Release assets are served via a redirect to a separate download host.
        connection.setInstanceFollowRedirects(true)
        connection.setRequestProperty("User-Agent", userAgent)
        connection.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream, */*")
        connection.getInputStream
      }
    }

  /** Extracts a Yomitan dictionary archive, whose term banks and index sit at
    * the root of the zip, into `destination`.
    */
  private def extract(archive: Path, destination: Path): Task[Unit] =
    ZIO.scoped {
      for {
        zip     <- ZIO.fromAutoCloseable(ZIO.attemptBlocking(new ZipFile(archive.toFile)))
        _       <- ZIO.attemptBlocking(Files.createDirectories(destination))
        root    <- ZIO.succeed(destination.normalize())
        entries <- ZIO.attemptBlocking {
                     import scala.jdk.CollectionConverters.*

                     zip.entries().asScala.filterNot(_.isDirectory).toList
                   }
        _ <- ZIO.foreachDiscard(entries) { entry =>
               val target = destination.resolve(entry.getName).normalize()

               for {
                 // The archive is downloaded from the internet, so don't trust its entry names: an
                 // entry like "../../etc/passwd" would otherwise be written outside the destination.
                 _ <- ZIO
                        .fail(
                          new Exception(s"Zip entry ${entry.getName} would be extracted outside $destination")
                        )
                        .unless(target.startsWith(root))
                 _ <- ZIO.attemptBlocking(Option(target.getParent).foreach(Files.createDirectories(_)))
                 _ <- ZIO.scoped {
                        ZIO
                          .fromAutoCloseable(ZIO.attemptBlocking(zip.getInputStream(entry)))
                          .flatMap { input =>
                            ZIO.attemptBlocking(
                              Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING)
                            )
                          }
                      }
               } yield ()
             }
      } yield ()
    }
}
