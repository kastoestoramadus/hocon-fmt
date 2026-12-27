package eu.ww86.hoconfmt

/** The comments a file opens with: a licence, an SPDX line, a banner. Nearly every real file has
  * one, detached from the first field by a blank line. Every comment stays, in place and in its own
  * spelling; the whitespace around it is formatted like the rest of the file.
  */
class HeaderSpec extends munit.FunSuite with HoconTestSupport {

  private val headers = List(
    ("a detached header stays detached", "# head\n\na : 1\n", "# head\n\na = 1\n"),
    ("the comment marker is kept", "// licence\n\na : 1\n", "// licence\n\na = 1\n"),
    ("several blank lines become one", "// licence\n\n\n# second\n\na  =  1\n", "// licence\n\n# second\n\na = 1\n"),
    ("a line of spaces is a blank line", "# head\n   \n\na : 1\n", "# head\n\na = 1\n"),
    ("blank lines before the header are dropped", "\n\n# head\n\na = 1\n", "# head\n\na = 1\n"),
    ("trailing spaces are dropped", "# head  \n\na = 1\n", "# head\n\na = 1\n"),
    ("an indented header moves to the margin", "  # head\n\na = 1\n", "# head\n\na = 1\n"),
    ("spacing inside a comment is kept", "#   head   er\n\na = 1\n", "#   head   er\n\na = 1\n"),
    ("a header above the first field stays attached", "# Copyright 2025\na : 1\n", "# Copyright 2025\na = 1\n"),
    ("a section comment stays with the field", "# head\n\n# section\na = 1\n", "# head\n\n# section\na = 1\n"),
    ("comments only", "# one\n# two\n", "# one\n# two\n"),
    ("comments only, a blank line after", "# only\n\n", "# only\n"),
    ("blank lines only before the first field", "\n\na = 1\n", "a = 1\n"),
    ("a braced root keeps its braces", "# head\n\n{ a : 1 }\n", "# head\n\n{ a = 1 }\n"),
    ("an empty braced root", "# head\n\n{}\n", "# head\n\n{}\n"),
    ("a comment in an empty braced root", "# head\n\n{ # c\n}\n", "# head\n\n{ # c\n}\n"),
    ("a header of several lines", "# one\n  # two\n\n\napp {\nname = x\n}\n", "# one\n# two\n\napp.name = x\n"),
    ("an array root", "# head\n\n[1,2]\n", "# head\n\n[1, 2]\n"),
    ("an include", "# head\n\n# why\ninclude \"x.conf\"\na : 1\n", "# head\n\n# why\ninclude \"x.conf\"\na = 1\n"),
    ("a byte order mark", "\ufeff# head\n\na : 1\n", "# head\n\na = 1\n"),
    ("a byte order mark after the header", "# head\n\n\ufeffa : 1\n", "# head\n\na = 1\n"),
    // sconfig keeps the carriage return of a comment: see SconfigDefectsSpec
    ("CRLF line endings", "# head\r\n\r\na : 1\r\n", "# head\r\n\na = 1\n"),
    ("HOCON syntax in a comment", "# ${x} \"\"\" { [\n\na : 1\n", "# ${x} \"\"\" { [\n\na = 1\n")
  )

  headers.foreach { case (name, source, expected) =>
    test(s"header: $name") {
      assertEquals(HoconFormatter.format(source), Right(expected))
      assertEquals(HoconFormatter.format(expected), Right(expected))
    }
  }

  test("a formatted file with a header is already formatted") {
    assertEquals(Verdict.of("# Copyright 2025\n\na = 1\n"), Verdict.AlreadyFormatted)
  }

  test("a refusal below a header names the file's own line") {
    val reason = HoconFormatter.format("# head\n\n\na = }\n").left.map(_.reason)
    assert(reason.left.exists(_.contains("4:")), reason.toString)
  }

  test("formatting a file with a header keeps its meaning") {
    val source = "# head\n\n# section\na : 1\nb : ${a}\n"
    assertSameMeaning(formatted(source), source, s"formatting changed the meaning of:\n$source")
  }

  test("comments elsewhere in the file are kept where they stand") {
    assertEquals(HoconFormatter.format("a = 1\n# mid\n\nb = 2\n"), Right("a = 1\n# mid\n\nb = 2\n"))
    assertEquals(HoconFormatter.format("a = 1\n# tail\n"), Right("a = 1\n# tail\n"))
    assertEquals(HoconFormatter.format("o {\n  a = 1\n  # last\n}\n"), Right("o {\n  a = 1\n  # last\n}\n"))
    assertEquals(HoconFormatter.format("a = [\n  1\n  # tail\n]\n"), Right("a = [\n  1\n  # tail\n]\n"))
  }
}
