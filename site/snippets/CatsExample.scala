import cats.effect.{IO, IOApp}
import fs2.Stream
import fs2.io.file.Files
import eu.ww86.hoconfmt.interop.cats.FileFormatter

object CatsExample extends IOApp.Simple {
  val config = """
    app {
          name : "demo"
      port=8080
        hosts=["a.example.com" ,"b.example.com"]
          timeout :   30s
    }
  """

  val run: IO[Unit] = Files[IO].tempFile.use { file =>
    for {
      _       <- Stream(config).through(Files[IO].writeUtf8(file)).compile.drain
      outcome <- FileFormatter[IO].format(file)
      text    <- Files[IO].readUtf8(file).compile.string
      _       <- IO.println(s"$outcome:\n$text")
    } yield ()
  }
}
