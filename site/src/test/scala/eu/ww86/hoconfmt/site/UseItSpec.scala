package eu.ww86.hoconfmt.site

import eu.ww86.hoconfmt.HoconFormatter
import com.raquo.laminar.api.L.*
import org.scalajs.dom
import scala.scalajs.js

class UseItSpec extends munit.FunSuite {
  def installed(hash: String = ""): js.Dynamic = {
    val document = FakeDom.document()
    val global   = js.Dynamic.global.globalThis
    global.updateDynamic("document")(document)
    global.updateDynamic("window")(
      js.Dynamic.literal(
        location = js.Dynamic.literal(hash = hash),
        addEventListener = js.Any.fromFunction2((_: String, _: js.Any) => ()),
        removeEventListener = js.Any.fromFunction2((_: String, _: js.Any) => ())
      )
    )
    val container = document.createElement("div")
    val _         = document.selectDynamic("body").appendChild(container)
    container
  }
  val unpublished                                                 = "v0.1.0 does not publish this module"
  def nodes(container: js.Dynamic, tag: String): List[js.Dynamic] =
    container
      .findAll((n: js.Dynamic) => n.tagName.asInstanceOf[String] == tag)
      .asInstanceOf[js.Array[js.Dynamic]]
      .toList
  def named(container: js.Dynamic, text: String): js.Dynamic =
    nodes(container, "BUTTON").find(_.textContent.asInstanceOf[String] == text).getOrElse(fail(s"missing $text"))
  override def afterEach(context: AfterEach): Unit = {
    js.Dynamic.global.globalThis.updateDynamic("window")(js.undefined)
    js.Dynamic.global.globalThis.updateDynamic("document")(js.undefined)
    super.afterEach(context)
  }
  test("integration pills are native buttons; only the chosen panel is mounted and its hash is kept") {
    val container = installed()
    val root      = render(container.asInstanceOf[dom.Element], UseIt())
    val expected  = List(
      "CLI native",
      "CLI npm",
      "CLI JVM",
      "pre-commit",
      "sbt",
      "Gradle",
      "Maven",
      "Mill",
      "Java / Kotlin",
      "Core",
      "cats-effect",
      "ZIO",
      "Scala.js"
    )
    expected.foreach(label =>
      assertEquals(
        named(container, label).getAttribute("aria-pressed").asInstanceOf[String],
        if (label == "sbt") "true" else "false"
      )
    )
    val _ = named(container, "sbt").fire("click")
    assertEquals(named(container, "sbt").getAttribute("aria-pressed").asInstanceOf[String], "true")
    assertEquals(js.Dynamic.global.window.location.hash.asInstanceOf[String], "#use-it-sbt")
    assertEquals(nodes(container, "PRE").size, 1)
    val _ = root.unmount()
  }
  test("hash restores a published API; code is editable and runs remotely until it names a dependency") {
    val container = installed("#use-it-core")
    val root      = render(container.asInstanceOf[dom.Element], UseIt())
    val box       = nodes(container, "TEXTAREA").head
    assert(box.value.asInstanceOf[String].contains("HoconFormatter"))
    assertEquals(named(container, "Run in Scastie").disabled.asInstanceOf[Boolean], false)
    assert(!container.textContent.asInstanceOf[String].contains(unpublished))
    box.updateDynamic("value")("//> using dep evil:library:1")
    val _ = box.fire("input")
    assert(container.textContent.asInstanceOf[String].contains("Dependencies are fixed"))
    assertEquals(named(container, "Run in Scastie").disabled.asInstanceOf[Boolean], true)
    val _ = root.unmount()
  }
  test("only the APIs whose coordinates are on Maven Central run remotely") {
    val tabs = List(
      ("core", true, true),
      ("cats", true, true),
      ("java", true, false), // published, but Scastie takes no Java
      ("zio", false, false),
      ("scalajs", false, false)
    )
    tabs.foreach { case (id, published, runs) =>
      val container = installed(s"#use-it-$id")
      val root      = render(container.asInstanceOf[dom.Element], UseIt())
      assertEquals(named(container, "Run in Scastie").disabled.asInstanceOf[Boolean], !runs, id)
      assertEquals(container.textContent.asInstanceOf[String].contains(unpublished), !published, id)
      val _ = root.unmount()
    }
  }
  test("every API rejects dependency and launcher directives before hand-off") {
    val container = installed("#use-it-zio")
    val root      = render(container.asInstanceOf[dom.Element], UseIt())
    val box       = nodes(container, "TEXTAREA").head
    List(
      "//> using dep x",
      "//> using scala 3",
      "import $ivy.`x:y:1`",
      "libraryDependencies += x",
      "scala-cli run main.scala"
    ).foreach { text =>
      box.updateDynamic("value")(text)
      val _ = box.fire("input")
      assert(container.textContent.asInstanceOf[String].contains("Dependencies are fixed"), text)
    }
    box.updateDynamic("value")("println(42)")
    val _ = box.fire("input")
    assert(!container.textContent.asInstanceOf[String].contains("Dependencies are fixed"))
    val _ = root.unmount()
  }
  test("the wave-2 command line channels say they are not published yet; sbt is the default") {
    val later  = "Not published at v0.1.0: this channel ships in wave 2. Until then run the JVM CLI from Maven Central."
    val native = installed("#use-it-native")
    val root   = render(native.asInstanceOf[dom.Element], UseIt())
    assert(native.textContent.asInstanceOf[String].contains(later))
    val _      = root.unmount()
    val npm    = installed("#use-it-npm")
    val second = render(npm.asInstanceOf[dom.Element], UseIt())
    assert(npm.textContent.asInstanceOf[String].contains(later))
    val _ = second.unmount()
    assertEquals(UseIt.fromHash(""), "sbt")
  }

  test("the Gradle tab says the plugin follows the first release, in the docs' words") {
    val container = installed("#use-it-gradle")
    val root      = render(container.asInstanceOf[dom.Element], UseIt())
    val note      = "The Gradle plugin is not on the Plugin Portal yet: it follows v0.1.0 at the same version."
    assert(container.textContent.asInstanceOf[String].contains(note))
    val usage = js.Dynamic.global.require("fs").readFileSync("docs/usage.md", "utf8").asInstanceOf[String]
    assert(usage.contains(note))
    val _ = root.unmount()
  }

  test("a channel built from a checkout names the version a checkout builds") {
    assert(UseItExamples.commands("gradle").contains("version \"0.1.1-SNAPSHOT\""), UseItExamples.commands("gradle"))
    assert(UseItExamples.commands("mill").contains("mill-hocon-fmt::0.1.1-SNAPSHOT"), UseItExamples.commands("mill"))
  }

  test("the pre-commit tab carries the wave-2 note, in the docs' words") {
    val container = installed("#use-it-pre-commit")
    val root      = render(container.asInstanceOf[dom.Element], UseIt())
    val note      = "The hooks ship in wave 2: they pin PyPI and npm versions published only then."
    assert(container.textContent.asInstanceOf[String].contains(note))
    val usage = js.Dynamic.global.require("fs").readFileSync("docs/usage.md", "utf8").asInstanceOf[String]
    assert(usage.contains(note))
    val _ = root.unmount()
  }

  test("the Mill channel reports tested second-wave status, as the usage document does") {
    val container = installed("#use-it-mill")
    val root      = render(container.asInstanceOf[dom.Element], UseIt())
    val note      = "Second-wave plugin: tested on Mill 1.1.4 and 1.1.10; excluded from the first publish selection."
    assert(container.textContent.asInstanceOf[String].contains(note))
    assert(!container.textContent.asInstanceOf[String].contains("plugin on hold"))
    val usage = js.Dynamic.global.require("fs").readFileSync("docs/usage.md", "utf8").asInstanceOf[String]
    assert(usage.contains(note))
    val _ = root.unmount()
  }

  test("displayed install commands are verbatim usage documentation") {
    val fs    = js.Dynamic.global.require("fs")
    val usage = fs.readFileSync("docs/usage.md", "utf8").asInstanceOf[String]
    assertEquals(
      UseItExamples.commands.keySet,
      Set("native", "npm", "jvm", "pre-commit", "sbt", "gradle", "maven", "mill")
    )
    UseItExamples.commands.values.foreach(command => assert(usage.contains(command), command))
    UseItExamples.actions.values.flatten.foreach(command => assert(usage.contains(command), command))
  }

  test("Scastie receives arbitrary edited code and only the chosen build") {
    val core    = UseIt.integrations.find(_.id == "core").get
    val code    = "object Main { def main(args: Array[String]): Unit = println(42) }"
    val url     = ScalaShowcase.scastieUrl(core, code).toOption.get
    val decoded = js.URIUtils.decodeURIComponent(url.drop(url.indexOf("inputs=") + 7))
    val inputs  = js.JSON.parse(decoded).asInstanceOf[js.Dynamic].SbtInputs
    assertEquals(inputs.code.asInstanceOf[String], code)
    assertEquals(inputs.sbtConfigExtra.asInstanceOf[String], ScalaShowcase.buildConfig(core))
    assertEquals(inputs.target.Scala3.scalaVersion.asInstanceOf[String], "3.9.0")
    assert(ScalaShowcase.scastieUrl(core, "import $ivy.`x:y:1`").isLeft)
  }

  // Scastie runs programs in one JVM: a second cats-effect program there finds the runtime of the
  // first one shut down and hangs until the 30-second limit.
  test("the cats-effect build asks Scastie for a JVM of its own") {
    val forks = UseIt.integrations.filter(i => ScalaShowcase.buildConfig(i).contains("run / fork := true")).map(_.id)
    assertEquals(forks, List("cats"))
  }

  // Scastie files what a forked run prints through sbt's log under the build output, which its console does not show.
  test("what the forked cats-effect run prints reaches Scastie's console") {
    val stdout = "run / outputStrategy := Some(StdoutOutput)"
    val direct = UseIt.integrations.filter(i => ScalaShowcase.buildConfig(i).contains(stdout)).map(_.id)
    assertEquals(direct, List("cats"))
  }

  test("every example formats a config of several lines, and visibly changes it") {
    UseItExamples.snippets.foreach { case (id, code) =>
      val config = code.split("\"\"\"", -1).lift(1).getOrElse(fail(s"$id has no config block"))
      val lines  = config.linesIterator.filter(_.trim.nonEmpty).toList
      assert(lines.size >= 4, s"$id: ${lines.size} lines")
      val formatted = HoconFormatter.format(config).fold(error => fail(s"$id: $error"), identity)
      assertNotEquals(formatted.linesIterator.map(_.trim).toList, lines.map(_.trim), id)
    }
  }

  test("the run button stands out, above the editor, with the reason it is off next to it") {
    val container = installed("#use-it-zio")
    val root      = render(container.asInstanceOf[dom.Element], UseIt())
    val button    = named(container, "Run in Scastie")
    assertEquals(button.className.asInstanceOf[String], "run-scastie")
    val text = container.textContent.asInstanceOf[String]
    assert(text.indexOf("so Run in Scastie stays off") < text.indexOf("Scala code"), text)
    val page = js.Dynamic.global.require("fs").readFileSync("site/src/main/resources/index.html", "utf8")
    assert(page.asInstanceOf[String].contains("button.run-scastie:disabled"))
    val _ = root.unmount()
  }

  test("API edits survive selecting another integration") {
    val container = installed("#use-it-core")
    val root      = render(container.asInstanceOf[dom.Element], UseIt())
    val box       = nodes(container, "TEXTAREA").head
    box.updateDynamic("value")("println(42)")
    val _ = box.fire("input")
    val _ = named(container, "ZIO").fire("click")
    val _ = named(container, "Core").fire("click")
    assertEquals(nodes(container, "TEXTAREA").head.value.asInstanceOf[String], "println(42)")
    val _ = root.unmount()
  }

}
