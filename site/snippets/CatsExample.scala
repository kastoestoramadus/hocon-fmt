import cats.effect.{IO, IOApp}
import fs2.Stream
import fs2.io.file.Files
import eu.ww86.hoconfmt.interop.cats.FileFormatter

object CatsExample extends IOApp.Simple {
  val run: IO[Unit] = Files[IO].tempFile.use { file =>
    for {
      _       <- Stream("app.port=8080").through(Files[IO].writeUtf8(file)).compile.drain
      outcome <- FileFormatter[IO].format(file)
      text    <- Files[IO].readUtf8(file).compile.string
      _       <- IO.println(s"$outcome: $text")
    } yield ()
  }
}
