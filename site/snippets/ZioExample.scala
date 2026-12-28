import zio.{ZIO, ZIOAppDefault}
import eu.ww86.hoconfmt.interop.zio.ZioFormatter

object ZioExample extends ZIOAppDefault {
  val config = """
    app {
          name : "demo"
      port=8080
        hosts=["a.example.com" ,"b.example.com"]
          timeout :   30s
    }
  """

  val run = ZioFormatter.verdict(config).flatMap(value => ZIO.succeed(println(value)))
}
