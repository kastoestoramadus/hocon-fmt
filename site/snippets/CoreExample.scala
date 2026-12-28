import eu.ww86.hoconfmt.{HoconFormatter, Verdict}

object CoreExample {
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
    Verdict.of(source) match {
      case Verdict.NeedsFormatting(text) => println(text)
      case Verdict.AlreadyFormatted      => println(source)
      case Verdict.Refused(reason)       => println(reason.reason)
    }
  }
}
