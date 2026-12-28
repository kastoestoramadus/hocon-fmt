import eu.ww86.hoconfmt.{HoconFormatter, Verdict}

object ScalaJsExample {
  def main(args: Array[String]): Unit = {
    val source = """
      app {
            name : "demo"
        port=8080
          hosts=["a.example.com" ,"b.example.com"]
            timeout :   30s
      }
    """
    println(HoconFormatter.format(source))
    println(Verdict.of(source))
  }
}
