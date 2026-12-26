package eu.ww86.hoconfmt

import org.ekrich.config.{ConfigException, ConfigFormatOptions, ConfigRenderOptions}
import org.ekrich.config.parser.ConfigDocumentFactory

/** Defects in sconfig itself, reproduced on bare sconfig with no code of ours involved. Most are in
  * `Config.render`, which the formatter no longer uses; the document engine's are in their own section.
  *
  * The division of labour in this project is that everything except `include` handling is the
  * library's job, so these are upstream bugs and not ours to fix in `HoconFormatter`.
  *
  * Each test asserts what sconfig *should* do, so it is RED while the bug is open. They are
  * therefore excluded from `sbt test` and from CI, and run on demand, on every platform, since
  * sconfig's Scala.js and Scala Native builds have defects of their own:
  *
  * {{{ sbt libraryDefects }}}
  *
  * When a future sconfig release fixes one, its test turns green - that is the signal to
  * update `docs/limitations.md` and the counts in `AGENTS.md`.
  *
  * Examples are taken from the HOCON specification.
  * @see
  *   https://github.com/lightbend/config/blob/main/HOCON.md
  */
class SconfigDefectsSpec extends munit.FunSuite with HoconTestSupport {

  test("library: 10000 nested objects parse and render without exhausting the stack") {
    // The JVM and JS fail within milliseconds; an unbounded parse on Native would need a process
    // timeout and a memory cap, which `sbt libraryDefects` does not set.
    assume(System.getProperty("java.vm.name", "") != "Scala Native", "unbounded recursion on Scala Native")
    val source = "a {" * 10000 + "x=1" + "}" * 10000
    assert(source.parsedConfig.root.render(HoconFormatter.renderOptions).nonEmpty)
  }

  /** The resolved value, independent of how it is rendered. Used to prove that a plain-language
    * equivalent really is equivalent, instead of assuming it.
    */
  def resolvedValue(s: String): String =
    s.parsedConfig.resolve().root.render(ConfigRenderOptions.concise)

  // --- Should render as the plain equivalent ----------------------------------------------------
  //
  // Each case pairs an input sconfig mis-renders with a plainly written config that means the same
  // thing and that sconfig renders correctly. The expected output is therefore the real target
  // text, not a guess: every test first asserts that both sides resolve to the same value.

  val shouldRenderLike = List(
    ("`+=` field separator", "a : [1]\na += 2", "a : [1, 2]"),
    ("self-referential substitution", "a : 1\na : ${a}", "a : 1"),
    (
      "array concatenation with a substitution",
      "path = [ /bin ]\npath = ${path} [ /usr/bin ]",
      "path = [ /bin, /usr/bin ]"
    ),
    (
      "string concatenation with a substitution",
      "path : \"a:b:c\"\npath : ${path}\":d\"",
      "path : \"a:b:c:d\""
    ),
    (
      "nested self-reference",
      "foo : { a : { c : 1 } }\nfoo : ${foo.a}\nfoo : { a : 2 }",
      "foo : { c : 1, a : 2 }"
    ),
    (
      "object concatenation with a substitution",
      "g = { size = 6 }\ne = ${g} { name = \"east\" }",
      "g = { size = 6 }\ne = { size = 6, name = \"east\" }"
    ),
    // The specification lets an implementation resolve this cycle to 1, to 2, or to an error,
    // requiring only that a and b end up equal. sconfig picks 1, which is a legal choice, so
    // that is what its rendering has to reflect.
    ("substitution cycle", "a : 1\nb : 2\na : ${b}\nb : ${a}", "a : 1\nb : 1"),
    // keepOriginOrder sorts by the line a field starts on and leaves fields sharing a line in no
    // defined order. A later definition wins, so this can change what a key resolves to.
    ("fields sharing a line", "z = 1, y = 2, x = 3", "z = 1\ny = 2\nx = 3"),
    (
      "fields of a one-line object",
      "app { name = svc, port = 8080 }",
      "app {\n  name = svc\n  port = 8080\n}"
    )
  )

  shouldRenderLike.foreach { case (name, broken, equivalent) =>
    test(s"library: $name should render as its plain equivalent") {
      assertEquals(
        resolvedValue(broken),
        resolvedValue(equivalent),
        s"premise of this test: the two forms must mean the same thing"
      )
      assertEquals(
        broken.renderedByLibrary,
        equivalent.renderedByLibrary,
        s"OPEN sconfig BUG: $name does not render as the equivalent [$equivalent]"
      )
    }
  }

  def numericSpellings = List("1e5", "1.0", "0.10")

  numericSpellings.foreach { spelling =>
    test(s"library: numeric spelling $spelling in a substituted string should survive rendering") {
      val source   = s"a = $spelling\nb = $${a}ms"
      val rendered = source.renderedByLibrary
      assert(rendered.parses.isSuccess, rendered)
      assertEquals(rendered.renderedByLibrary, rendered)
      assertEquals(rendered.parsedConfig.resolve().getString("b"), source.parsedConfig.resolve().getString("b"))
    }
  }

  test("library: numeric spelling one substitution away should survive rendering") {
    val source = "a = 1e5\nb = ${a}\nc = ${b}ms"
    assertEquals(source.renderedByLibrary.parsedConfig.resolve().getString("c"), "1e5ms")
  }

  test("library: getString of a number should survive rendering without a substitution") {
    val source = "a = 1e5"
    assertEquals(source.renderedByLibrary.parsedConfig.getString("a"), source.parsedConfig.getString("a"))
  }

  test("library: an overflowing number should keep its type after rendering") {
    val source = "a = 1e400"
    assertEquals(
      source.renderedByLibrary.parsedConfig.getValue("a").valueType,
      source.parsedConfig.getValue("a").valueType
    )
  }

  // --- Should keep every comment -----------------------------------------------------------------
  // sconfig attaches a comment to the field after it, so a comment with no field after it has
  // nowhere to go and is dropped. Comments carry no meaning, so the target is only that the text
  // survives.

  def commentsWithNoFieldAfter = Map(
    "after the last field" -> ("a : 1\n# trailing", "trailing"),
    "last in an object"    -> ("o {\n  a : 1\n  # last in the object\n}", "last in the object")
  )

  // A blank line ends the attachment as well: a comment above one is dropped even though a field
  // does follow, as a parse shows - the comment never reaches the field's origin. Verified with
  // ConfigFactory.parseString("# head\n\na = 1"): a's origin.comments is empty, while without the
  // blank line it holds " head". A blank line inside a comment block does the same to the part
  // above it. This is what nearly every real file trips over, since most start with a licence
  // header or a banner followed by a blank line: of 23 reference.conf files from Akka, Pekko,
  // Play, Kamon, Gatling and ssl-config, 20 hold such a comment and are refused. Of 1,650 real files
  // from GitHub, 818 (49.6%) are refused for this or for a comment with no field after it.
  def commentAboveABlankLine = Map(
    "above a blank line at the top of the file" -> ("# Copyright 2025\n\na : 1", "Copyright 2025"),
    "above a blank line inside an object"       ->
      ("o {\n  a : 1\n  # one\n\n  # two\n  b : 2\n}", "one")
  )

  (commentsWithNoFieldAfter ++ commentAboveABlankLine).foreach { case (name, (raw, comment)) =>
    test(s"library: a comment $name should survive rendering") {
      val rendered = raw.renderedByLibrary
      assert(rendered.contains(comment), s"OPEN sconfig BUG: comment [$comment] dropped: [$rendered]")
    }
  }

  // The render of `a = "\ud83d"` is `a = <U+D83D>`: a string UTF-8 cannot encode. Writing it to a
  // file turns the character into '?', so the text no longer parses. An escape would survive.
  List("a value" -> "a = \"\\ud83d\"", "a key" -> "\"\\ud83d\" = 1").foreach { (name, raw) =>
    test(s"library: an unpaired surrogate in $name should render as text UTF-8 can carry") {
      val rendered = raw.renderedByLibrary
      val utf8     = java.nio.charset.StandardCharsets.UTF_8
      assert(
        String(rendered.getBytes(utf8), utf8) == rendered,
        s"OPEN sconfig BUG: the render does not survive UTF-8: [${rendered.map(c => f"\\u${c.toInt}%04x").mkString}]"
      )
    }
  }

  // The `+=` desugaring puts the comment of the appended field on both halves of the expansion:
  // `# c` above `a += 2` renders once above the key and again inside the appended array, so the
  // output holds a comment the author never wrote. Loss is not the only way a render can change
  // what someone wrote down; the formatter refuses the double as it refuses a drop.
  test("library: a comment on an appended field should survive rendering once") {
    val rendered = "# c\na += 2".renderedByLibrary
    val held     = HoconText.comments(rendered).count(_ == "c")
    assertEquals(held, 1, s"OPEN sconfig BUG: the comment was rendered $held times: [$rendered]")
  }

  // --- Should read back what it renders, on every platform ----------------------------------------

  // On Scala.js, rendering an object nested 32 or more deep gives text that fails to parse with
  // "empty path"; 31 is fine, as is a 32-segment dotted path. The JVM and Native builds are fine.
  test("library: an object nested 40 deep should render as text that parses back") {
    val nested   = (0 until 40).map(i => s"k$i { ").mkString + "v = 1" + " }" * 40
    val rendered = nested.renderedByLibrary
    assert(rendered.parses.isSuccess, s"OPEN sconfig BUG: rendered text does not parse: ${rendered.parses}")
  }

  // Found by FormatterPropertiesSpec. Inside an array, a one-field object that cannot be rendered on
  // one line loses its braces: `a : [ { b : ${?X} } ]` becomes `a: [ b: ${?X} ]`. Two fields, or a
  // field that fits on one line (`{ # x\n b : 1 }` does), keep them.
  def oneFieldObjectsInAnArray = Map(
    "holding a substitution"                   -> "a : [ { b : ${?X} } ]",
    "whose field is an object, with a comment" -> "a : [ { # x\n b.c : 1 } ]"
  )

  oneFieldObjectsInAnArray.foreach { case (name, raw) =>
    test(s"library: a one-field object $name, in an array, should render as text that parses back") {
      val rendered = raw.renderedByLibrary
      assert(rendered.parses.isSuccess, s"OPEN sconfig BUG: rendered text does not parse: [$rendered]")
    }
  }

  // The env-override idiom: a default, then `${?ENV}` for the same key. It stays an unresolved merge,
  // which sconfig renders as a banner of comments; at the root the text does not parse, inside an
  // object every pass adds another banner. No plain equivalent exists, since the variable is the
  // point. Of 1,650 real files from GitHub, 357 (21.6%) are refused for it.
  def envOverrides = Map(
    "at the root"      -> "port = 8080\nport = ${?PORT}",
    "inside an object" -> "http {\n  host = localhost\n  host = ${?HOST}\n  port = 80\n}"
  )

  envOverrides.foreach { case (name, raw) =>
    test(s"library: an env override $name should render as text that renders the same again") {
      val rendered = raw.renderedByLibrary
      assert(rendered.parses.isSuccess, s"OPEN sconfig BUG: rendered text does not parse: [$rendered]")
      assertEquals(rendered.renderedByLibrary, rendered, "OPEN sconfig BUG: a second render changes the text")
    }
  }

  // --- Should accept what the specification allows -----------------------------------------------
  // These fail at parse time, so there is no rendering to compare: the target is that they parse.

  def rejectedOnInput = Map(
    "an array at the file root"         -> """[ "a", "b" ]""",
    "the `[]` env-variable list suffix" -> "my-list = ${MY_LIST[]}"
  )

  rejectedOnInput.foreach { case (name, raw) =>
    test(s"library: should parse $name") {
      val outcome = raw.parses
      assert(
        outcome.isSuccess,
        s"OPEN sconfig BUG: the HOCON specification allows $name, sconfig refuses it: " +
          outcome.failed.map(_.getMessage).getOrElse("")
      )
    }
  }

  // --- The document engine, which the formatter runs on -------------------------------------------

  def formattedByLibrary(source: String): String =
    ConfigDocumentFactory.parseString(source).format(ConfigFormatOptions.defaults).render

  test("library: CRLF line endings should format alike with and without a comment") {
    val formatted = formattedByLibrary("a = 1 # c\r\nb = 2\r\n")
    assert(!formatted.contains("# c\r\nb = 2\n"), s"OPEN sconfig BUG: mixed line endings: [$formatted]")
  }

  test("library: a signed unicode escape should be rejected (ekrich/sconfig#640)") {
    val _ = intercept[ConfigException](formattedByLibrary("a = \"\\u+041\""))
  }

  def parseTime(source: String): Long = {
    val started = System.nanoTime()
    val parsed  = source.parsedConfig
    assert(parsed.root.size > 0)
    System.nanoTime() - started
  }

  test("library: many dotted keys sharing an object should parse near the nested spelling's cost") {
    val leaves    = (0 until 8000).map(i => s"k$i = 1\n").mkString
    val nested    = "a { b {\n" + leaves + "}}\n"
    val dotted    = (0 until 8000).map(i => s"a.b.k$i = 1\n").mkString
    val _         = parseTime(nested)
    val reference = parseTime(nested)
    val elapsed   = parseTime(dotted)
    assert(
      elapsed <= reference * 20 + 200000000L,
      s"OPEN sconfig BUG: dotted parse $elapsed ns, nested parse $reference ns (20x plus 200 ms allowance)"
    )
  }

  test("library: repeated appends should parse near a literal array's cost") {
    val literal   = "k = [" + List.fill(8000)("1").mkString(",") + "]"
    val _         = parseTime(literal)
    val reference = parseTime(literal)
    val elapsed   = parseTime("k += 1\n" * 8000)
    assert(
      elapsed <= reference * 20 + 200000000L,
      s"OPEN sconfig BUG: append parse $elapsed ns, literal parse $reference ns (20x plus 200 ms allowance)"
    )
  }

}
