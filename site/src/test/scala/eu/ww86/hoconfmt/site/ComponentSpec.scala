package eu.ww86.hoconfmt.site

import com.raquo.laminar.api.L.*
import com.raquo.laminar.nodes.ReactiveElement
import org.scalajs.dom

import scala.concurrent.ExecutionContext.Implicits.global
import scala.concurrent.{Future, Promise}
import scala.scalajs.js

import eu.ww86.hoconfmt.{ExampleData, Verdict}

/** The components themselves, mounted into the fake document. `Playground.verdicts` and
  * `ContributionsView.boardUpdates` are covered elsewhere; what those tests cannot see is the
  * wiring in `apply` — which signal reaches which pane, and when a section goes looking for an
  * answer. The wiring this pins down (a verdict per keystroke, a refresh started while building
  * the section) once passed every other suite in this project.
  */
class ComponentSpec extends munit.FunSuite {

  val storyTitles = List(
    "Three people edited this file",
    "Set twice, only one counts",
    "Dev defaults, prod overrides",
    "A real library file",
    "A typo",
    "The safety net"
  )

  /** A GitHub that answers only when the test says so, and counts what was asked. */
  final class Github(responses: Map[String, (Int, String)] = Map.empty) {
    val searched = scala.collection.mutable.ListBuffer.empty[String]
    val waiting  = scala.collection.mutable.ListBuffer.empty[() => Unit]
    val store    = scala.collection.mutable.Map.empty[String, String]

    def answer(): Unit = {
      val pending = waiting.toList
      waiting.clear()
      pending.foreach(_.apply())
    }

    def window(document: js.Dynamic): js.Dynamic = js.Dynamic.literal(
      document = document,
      location = js.Dynamic.literal(hash = ""),
      addEventListener = js.Any.fromFunction2((_: String, _: js.Any) => ()),
      removeEventListener = js.Any.fromFunction2((_: String, _: js.Any) => ()),
      fetch = js.Any.fromFunction2 { (url: String, _: js.Any) =>
        searched += url
        new js.Promise[js.Any]((resolve, _) => {
          waiting += (() => {
            val _ = resolve(
              js.Dynamic.literal(
                status = responses.get(url).fold(200)(_._1),
                text = js.Any.fromFunction0(() =>
                  js.Promise.resolve(
                    responses.get(url).fold("""{"total_count":0,"items":[]}""")(_._2)
                  )
                )
              )
            )
          })
        })
      },
      localStorage = js.Dynamic.literal(
        getItem = js.Any.fromFunction1[String, String | Null](key => store.getOrElse[String | Null](key, null)),
        setItem = js.Any.fromFunction2 { (key: String, value: String) =>
          store.update(key, value)
          ()
        }
      ),
      // The pane sync writes on the next animation frame, so that a browser finishes delivering
      // its resize observations first. The fake runs that frame at once: the reaction chain stays
      // synchronous, which is what the fake DOM's depth cap counts.
      requestAnimationFrame = js.Any.fromFunction1 { (callback: js.Function1[Double, Unit]) =>
        callback(0.0)
        0
      }
    )
  }

  override def afterEach(context: AfterEach): Unit = {
    // Node has no window or document of its own; a fake left behind would be a trap for the next suite.
    val global = js.Dynamic.global.globalThis
    global.updateDynamic("document")(js.undefined)
    global.updateDynamic("window")(js.undefined)
    super.afterEach(context)
  }

  /** Installs the fake browser and returns the container its body holds: a mounted element has to
    * be inside the fake document's tree, or Laminar refuses to render into it.
    */
  def install(github: Github): js.Dynamic = {
    val document = FakeDom.document()
    val global   = js.Dynamic.global.globalThis
    global.updateDynamic("document")(document)
    global.updateDynamic("window")(github.window(document))
    val container = document.createElement("div")
    val _         = document.selectDynamic("body").appendChild(container)
    container
  }

  def mount(container: js.Dynamic)(element: => HtmlElement): RootNode =
    render(container.asInstanceOf[dom.Element], element)

  def settle(ms: Int): Future[Unit] = {
    val done = Promise[Unit]()
    val _    = js.timers.setTimeout(ms) { done.success(()); () }
    done.future
  }

  def hasClass(name: String)(node: js.Dynamic): Boolean =
    node.className.asInstanceOf[String].split(" ").contains(name)

  def find(container: js.Dynamic, name: String): js.Dynamic =
    container
      .find(hasClass(name))
      .asInstanceOf[js.UndefOr[js.Dynamic]]
      .getOrElse(fail(s"""nothing with class "$name" under the mounted component"""))

  def findAll(container: js.Dynamic, name: String): List[js.Dynamic] =
    container.findAll(hasClass(name)).asInstanceOf[js.Array[js.Dynamic]].toList

  def children(node: js.Dynamic): List[js.Dynamic] =
    node.childNodes.asInstanceOf[js.Array[js.Dynamic]].toList

  def stateLine(container: js.Dynamic): String =
    find(container, "state-line").textContent.asInstanceOf[String]

  def statusElement(container: js.Dynamic): js.Dynamic =
    children(find(container, "status"))
      .find(_.nodeType.asInstanceOf[Int] == 1)
      .getOrElse(fail("the status line is empty"))

  /** The playground's two panes, in the page's order: input first, output second. */
  def panes(container: js.Dynamic): (js.Dynamic, js.Dynamic) =
    findAll(container, "conf") match {
      case input :: output :: Nil => (input, output)
      case areas                  => fail(s"expected two panes, found ${areas.size}")
    }

  def type_(pane: js.Dynamic, text: String): Unit = {
    pane.updateDynamic("value")(text)
    val _ = pane.fire("input")
  }

  /** What a browser reports once a drag has resized a pane: the fake ResizeObserver hears of the
    * new box height, and every height write the page answers with re-fires it.
    */
  def fireResize(pane: js.Dynamic, heightPx: Int): Unit = {
    val _ = js.Dynamic.global.document.fireResize(pane, heightPx)
  }

  /** The height a pane carries in its inline style, the way a browser reports it. */
  def styleHeight(pane: js.Dynamic): String =
    pane.style.getPropertyValue("height").asInstanceOf[String]

  /** What the page is supposed to show for a text: the core's own answer, not a second opinion. */
  def formatted(text: String): String = Verdict.of(text) match {
    case Verdict.NeedsFormatting(output) => output
    case _                               => text
  }

  /** The page is supposed to lead with what works and how to use it; Laminar sets `id` as a
    * property, so that is where the section order is read from.
    */
  def idOf(node: js.Dynamic): String = {
    val id = node.id
    if (js.isUndefined(id) || id == null) "" else id.asInstanceOf[String]
  }

  // --- the page --------------------------------------------------------------------------------

  test("the page shows release scope and refusals before the limits and upstream work") {
    val github    = Github()
    val container = install(github)
    val root      = mount(container)(Page())
    val sections  = children(find(container, "page")).map(idOf).filter(_.nonEmpty)
    assertEquals(sections, List("playground", "release-scope", "use-it", "release-refusals", "limits", "contributions"))
    val scope = find(container, "release-scope").textContent.asInstanceOf[String]
    assert(scope.contains("What v0.1.0 covers"), scope)
    assert(
      scope.contains(
        "the JVM core, the cats-effect adapter, the command line, the Java API and the sbt 1.x and Maven plugins"
      ),
      scope
    )
    val page = container.textContent.asInstanceOf[String]
    assert(
      page.contains(
        "The first release covers the JVM core, the cats-effect adapter, the command line, the Java API and the sbt 1.x and Maven plugins."
      ),
      page
    )
    assert(scope.contains("The Gradle plugin follows at the same version"), scope)
    val refusals = find(container, "release-refusals")
    val prose    = refusals.textContent.asInstanceOf[String]
    assert(prose.contains("67 of 1,257 files (5.3%)"), prose)
    assert(prose.contains("parser test fixtures") && prose.contains("not a production prevalence estimate"), prose)
    assert(prose.contains("Lightbend's parser rejects 65 of them too"), prose)
    assert(!container.textContent.asInstanceOf[String].contains("playground's fork"))
    assert(prose.contains("include \"defaults.conf\", zone = \"us\""), prose)
    assert(prose.contains("The document engine keeps the include and field on their original line"), prose)
    assert(prose.contains("The command line and playground use the same engine"), prose)
    assertEquals(
      formatted("include \"defaults.conf\", zone = \"us\""),
      "include \"defaults.conf\", zone = \"us\"\n"
    )
    val links = refusals
      .findAll((node: js.Dynamic) => node.nodeName.asInstanceOf[String] == "A")
      .asInstanceOf[js.Array[js.Dynamic]]
      .toList
    assert(links.exists(_.getAttribute("href").asInstanceOf[String] == Status.limitationsPage))
    val _ = root.unmount()
  }

  test("the upstream section ships collapsed by default") {
    val github    = Github()
    val container = install(github)
    val root      = mount(container)(Page())
    val upstream  = find(container, "upstream")
    assertEquals(upstream.nodeName.asInstanceOf[String], "DETAILS")
    assert(
      !upstream.hasAttribute("open").asInstanceOf[Boolean],
      "the upstream work stays closed until the reader opens it"
    )
    val summary = children(upstream).head
    assertEquals(summary.nodeName.asInstanceOf[String], "SUMMARY")
    assert(children(upstream).size > 1, "the content is all there, only hidden")
    val _ = root.unmount()
  }

  test("the page opens with a short TL;DR and a copyable quick start") {
    val container = install(Github())
    val root      = mount(container)(Page())
    val tagline   = find(container, "tagline")
    val tldr      = find(container, "tldr")
    val bullets   = children(tldr).filter(_.nodeName.asInstanceOf[String] == "LI")
    assertEquals(bullets.size, 3, "what it is and what it refuses, where it runs, and try it")
    val prose = tagline.textContent.asInstanceOf[String] + " " +
      bullets.map(_.textContent.asInstanceOf[String]).mkString(" ")
    val words = prose.split("\\s+").count(_.nonEmpty)
    println(s"TL;DR: $words words")
    assert(words < 60, s"the TL;DR must stay short, found $words words")
    val links = bullets.last
      .findAll((node: js.Dynamic) => node.nodeName.asInstanceOf[String] == "A")
      .asInstanceOf[js.Array[js.Dynamic]]
      .toList
      .map(_.getAttribute("href").asInstanceOf[String])
    assertEquals(links, List("#playground"), "the third bullet points at the playground below")
    val sections = children(find(container, "page")).filter(node => idOf(node) == "playground")
    assertEquals(
      sections.map(_.nodeName.asInstanceOf[String]),
      List("SECTION"),
      "and the playground is a real section to land on"
    )
    val quickStart = find(container, "quick-start").textContent.asInstanceOf[String]
    assert(quickStart.contains("cs launch eu.ww86:hocon-fmt-cli_3:0.1.0 -- --check application.conf"), quickStart)
    assert(!quickStart.contains("checkout"), quickStart)
    val _ = root.unmount()
  }

  test("the header carries the build's stamp, a muted local build when the build was told nothing") {
    val container = install(Github())
    val root      = mount(container)(Page())
    val header    = find(container, "page-head")
    assertEquals(header.nodeName.asInstanceOf[String], "HEADER")
    val stamp = find(container, "deploy")
    assert(children(header).exists(_ eq stamp), "the stamp belongs to the header, whose corner it marks")
    assert(hasClass("muted")(stamp), "small and muted, not shouting")
    assertEquals(
      stamp.textContent.asInstanceOf[String],
      "local build",
      "a test build inherits no deploy values, so it says so"
    )
    val _ = root.unmount()
  }

  // --- the playground --------------------------------------------------------------------------

  test("the playground formats the first example on the spot, and asks the network for nothing") {
    val github          = Github()
    val container       = install(github)
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    val example         = ExampleData.showcase.headOption.fold("")(_.input)
    assertEquals(input.value.asInstanceOf[String], example)
    assertEquals(output.value.asInstanceOf[String], formatted(example))
    assert(find(container, "status").textContent.asInstanceOf[String].contains("Formatted"))
    assertEquals(github.searched.toList, Nil, "the playground runs the core in the page, not on a server")
    val _ = root.unmount()
  }

  test("a burst of typing settles on its last text and replaces the status once") {
    val github          = Github()
    val container       = install(github)
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    val status          = statusElement(container)
    type_(input, "a = 2")
    type_(input, "a   =   3")
    settle(500).map { _ =>
      assertEquals(input.value.asInstanceOf[String], "a   =   3")
      assertEquals(output.value.asInstanceOf[String], formatted("a   =   3"))
      assert(!(statusElement(container) eq status), "a new text must replace the status")
      val _ = root.unmount()
      ()
    }
  }

  test("a burst that ends on the text already on screen leaves the status and the panes alone") {
    val github          = Github()
    val container       = install(github)
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    val settled         = input.value.asInstanceOf[String]
    val status          = statusElement(container)
    type_(input, "a = 2")
    type_(input, settled)
    settle(500).map { _ =>
      assert(statusElement(container) eq status, "equal text must not recompute the verdict or rebuild the status")
      assertEquals(output.value.asInstanceOf[String], formatted(settled))
      val _ = root.unmount()
      ()
    }
  }

  test("a pane dragged to a height takes the other pane with it, and settles") {
    val container       = install(Github())
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    assertEquals(styleHeight(input), "", "the stylesheet's default height rules until the first drag")
    fireResize(input, 420)
    assertEquals(styleHeight(input), "420px")
    assertEquals(styleHeight(output), "420px", "the owner: grab one window, both grow")
    fireResize(output, 260)
    assertEquals(styleHeight(input), "260px")
    assertEquals(styleHeight(output), "260px")
    // The fake re-fires the observers on every height write, one chain deeper each time, so a
    // sync that answered its own writes with a fresh height would fail here instead of hanging.
    val _ = root.unmount()
  }

  test("an example button puts its example back into both panes") {
    val github          = Github()
    val container       = install(github)
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    val buttons         = findAll(container, "example")
    val example         = ExampleData.showcase.headOption.fold("")(_.input)
    assertEquals(buttons.size, ExampleData.showcase.size + ExampleData.more.size)
    type_(input, "[1, 2]\n")
    settle(500)
      .flatMap { _ =>
        assertEquals(output.value.asInstanceOf[String], "[1, 2]\n", "an accepted root array stays as typed")
        val _ = buttons.head.fire("click")
        settle(500)
      }
      .map { _ =>
        assertEquals(input.value.asInstanceOf[String], example)
        assertEquals(output.value.asInstanceOf[String], formatted(example))
        val _ = root.unmount()
        ()
      }
  }

  test("the six stories show formatting, refusals, and preserved duplicate comments") {
    val container = install(Github())
    val root      = mount(container)(Playground())
    val buttons   = findAll(container, "example")
    assertEquals(buttons.take(6).map(_.textContent.asInstanceOf[String]), storyTitles)
    val (input, output) = panes(container)
    buttons
      .take(6)
      .zipWithIndex
      .foldLeft(Future.successful(())) { case (done, (button, index)) =>
        done.flatMap { _ =>
          val _ = button.fire("click")
          settle(250).map { _ =>
            val example = ExampleData.showcase(index)
            assertEquals(input.value.asInstanceOf[String], example.input)
            assertEquals(output.value.asInstanceOf[String], formatted(example.input))
            val status = find(container, "status").textContent.asInstanceOf[String]
            val states =
              List("Formatted", "Formatted", "Formatted", "Already formatted", "Left unchanged", "Already formatted")
            assert(status.contains(states(index)), status)
            if index == 1 then {
              val finding = find(container, "findings").textContent.asInstanceOf[String]
              assert(finding.contains("service.port"), finding)
              assert(finding.contains("line 1") && finding.contains("line 3"), finding)
            }
            if index == 4 then assert(status.contains("playground: 4"), status)
            if index == 5 then assert(output.value.asInstanceOf[String].contains("Keep this operational note"))
            println(s"Story ${index + 1}: ${example.title}: $status")
          }
        }
      }
      .map { _ =>
        val _ = root.unmount(); ()
      }
  }

  test("the catalogue examples follow the stories and every refusal explains preserved input") {
    val container = install(Github())
    val root      = mount(container)(Playground())
    val buttons   = findAll(container, "example")
    assertEquals(
      buttons.drop(ExampleData.showcase.size).map(_.textContent.asInstanceOf[String]),
      ExampleData.more.map(_.title)
    )
    assert(find(container, "more-examples").textContent.asInstanceOf[String].contains("More examples"))
    val (input, output) = panes(container)
    buttons
      .zip(ExampleData.showcase ++ ExampleData.more)
      .foldLeft(Future.successful(())) { case (done, (button, example)) =>
        done.flatMap { _ =>
          val _ = button.fire("click")
          settle(250).map { _ =>
            assertEquals(input.value.asInstanceOf[String], example.input)
            assertEquals(output.value.asInstanceOf[String], formatted(example.input))
            Verdict.of(example.input) match {
              case Verdict.Refused(_) =>
                val status = find(container, "status").textContent.asInstanceOf[String]
                assert(status.contains("Left unchanged"), status)
                assert(status.contains("Your input is unchanged"), status)
                assert(find(container, "refusal-detail").textContent.asInstanceOf[String].nonEmpty)
                val _ = find(container, "resolved-tab").fire("click")
                assertEquals(output.value.asInstanceOf[String], example.input)
                val _ = find(container, "formatted-tab").fire("click")
                println(s"Refusal ${example.id}: $status")
              case _ => ()
            }
          }
        }
      }
      .map { _ =>
        val _ = root.unmount(); ()
      }
  }

  test("upstream gaps show one short linked line: issue, fix, and where it stands") {
    val container = install(Github())
    val root      = mount(container)(Playground())
    val cases     = List(
      (2, "600", "in sconfig 2.1.0; #600 open"),
      (3, "647", "Open draft, awaiting the maintainer"),
      (10, "598", "Our fix is in sconfig 2.1.0")
    )
    cases
      .foldLeft(Future.successful(())) { case (done, (index, fix, state)) =>
        done.flatMap { _ =>
          val _ = findAll(container, "example")(index).fire("click")
          settle(250).map { _ =>
            val note = find(container, "upstream-note")
            val text = note.textContent.asInstanceOf[String]
            assert(text.contains("Published core"), text)
            assert(text.contains(s"#$fix") && text.contains(state), text)
            val links = note
              .findAll((n: js.Dynamic) => n.nodeName.asInstanceOf[String] == "A")
              .asInstanceOf[js.Array[js.Dynamic]]
              .toList
            assert(links.size >= 2, "issue and fix must both be links")
            println(s"Upstream example $index: $text")
          }
        }
      }
      .map { _ =>
        val _ = root.unmount(); ()
      }
  }

  test("style choices shrink the first story's diff and resolution shows local production values") {
    val container   = install(Github())
    val root        = mount(container)(Playground())
    val (_, output) = panes(container)
    val before      = output.value.asInstanceOf[String]
    val _           = find(container, "nesting-option").fire("click")
    settle(250)
      .flatMap { _ =>
        val after  = output.value.asInstanceOf[String]
        val source = ExampleData.showcase.head.input
        assert(Status.changedLines(source, after) < Status.changedLines(source, before))
        val _ = findAll(container, "example")(2).fire("click")
        settle(250)
      }
      .map { _ =>
        assert(output.value.asInstanceOf[String].contains("include"))
        assert(output.value.asInstanceOf[String].contains("${?PORT}"))
        val _        = find(container, "resolved-tab").fire("click")
        val resolved = output.value.asInstanceOf[String]
        assert(resolved.contains("9000"), resolved)
        assert(resolved.contains("production"), resolved)
        assert(!resolved.contains("${?PORT}"), resolved)
        assert(!resolved.contains("__INCLUDE_"), resolved)
        assert(find(container, "resolution-note").textContent.asInstanceOf[String].contains("Includes are not loaded"))
        val _ = find(container, "formatted-tab").fire("click")
        assert(output.value.asInstanceOf[String].contains("include"))
        val _ = root.unmount()
        ()
      }
  }

  test("resolution preserves user placeholders, explains missing values, and resolves kept duplicates") {
    val container       = install(Github())
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    type_(input, "__INCLUDE_0 = user-value\n")
    settle(250)
      .flatMap { _ =>
        val _ = find(container, "resolved-tab").fire("click")
        assert(output.value.asInstanceOf[String].contains("user-value"))
        type_(input, "value = ${MISSING}\n")
        settle(250)
      }
      .flatMap { _ =>
        assert(output.value.asInstanceOf[String].startsWith("Resolution unavailable:"))
        val safety = ExampleData.showcase.last.input
        type_(input, safety)
        settle(250).map { _ =>
          assertEquals(output.value.asInstanceOf[String], "service.port = 9000\n")
          assert(find(container, "findings").textContent.asInstanceOf[String].contains("service.port"))
          val _ = find(container, "formatted-tab").fire("click")
          assertEquals(output.value.asInstanceOf[String], safety)
          type_(input, "a = 1\n")
        }
      }
      .flatMap(_ => settle(250))
      .map { _ =>
        assertEquals(find(container, "findings").textContent.asInstanceOf[String], "")
        val _ = root.unmount()
        ()
      }
  }

  test("the resolved view keeps source key order instead of sorting") {
    val container       = install(Github())
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    type_(input, "z = 1\ny = 2\nx = 3\n")
    settle(250).map { _ =>
      val _        = find(container, "resolved-tab").fire("click")
      val rendered = output.value.asInstanceOf[String]
      assertEquals(
        rendered.linesIterator.filter(_.contains(" = ")).map(_.takeWhile(_ != ' ')).toList,
        List("z", "y", "x")
      )
      val _ = root.unmount()
      ()
    }
  }

  test("the playground formats a shared fixture exactly as the command line does") {
    // The same input and expectation as CmdApiSpec's "the command line formats the page's shared
    // fixture": one fixture, two engines (this page's core and the CLI's), one pinned output.
    val source =
      "# settings\nz : 1\no { x  :  2 }\ny : ${z}\ninclude \"defaults.conf\"\nname : \"orders\"\nx = 3\n"
    val expected =
      "# settings\nz = 1\no.x = 2\ny = ${z}\ninclude \"defaults.conf\"\nname = \"orders\"\nx = 3\n"
    val container       = install(Github())
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    type_(input, source)
    settle(250).map { _ =>
      assertEquals(output.value.asInstanceOf[String], expected)
      val _ = root.unmount()
      ()
    }
  }

  test("the style switches shape the resolved view too: its text goes through our renderer") {
    val container   = install(Github())
    val root        = mount(container)(Playground())
    val (_, output) = panes(container)
    val _           = find(container, "resolved-tab").fire("click")
    val plain       = output.value.asInstanceOf[String]
    // What sconfig renders resolved is raw text again, so each switch must reach it through our
    // renderer: the defaults here are the formatter's (spaced `=`, single-key object flattened).
    assert(plain.contains("name = orders"), plain)
    assert(plain.contains("database.host = localhost"), plain)
    val _ = find(container, "separator-option").fire("click")
    settle(250)
      .flatMap { _ =>
        val colons = output.value.asInstanceOf[String]
        assert(colons != plain, s"the separator switch must reach the resolved view:\n$plain\nvs\n$colons")
        assert(colons.contains("name: orders"), colons)
        val _ = find(container, "nesting-option").fire("click")
        settle(250)
      }
      .flatMap { _ =>
        val nested = output.value.asInstanceOf[String]
        assert(nested.contains("database {"), nested)
        assert(nested.contains("\n    host:"), nested)
        val _ = find(container, "indent-option").fire("click")
        settle(250)
      }
      .map { _ =>
        val wide = output.value.asInstanceOf[String]
        assert(wide.contains("\n    name:"), wide)
        assert(wide.contains("\n        host:"), wide)
        val _ = root.unmount()
        ()
      }
  }

  // --- the contributions section ---------------------------------------------------------------

  test("building the contributions section asks GitHub nothing; mounting it asks once per repository") {
    val github    = Github()
    val container = install(github)
    val section   = ContributionsView()
    assertEquals(github.searched.toList, Nil, "building the section must not start the refresh")
    val _ = mount(container)(section)
    assertEquals(github.searched.size, Library.values.size)
    assertEquals(github.searched.distinct.size, Library.values.size, "one request per repository, no repeats")
    assert(stateLine(container).contains("checking GitHub"), stateLine(container))
    assert(findAll(container, "library").isEmpty, "the list waits for the answer")
  }

  test("a mounted section settles on the answer and lists what the answer brought") {
    val github    = Github()
    val container = install(github)
    val _         = mount(container)(ContributionsView())
    github.answer()
    settle(50).map { _ =>
      assert(stateLine(container).startsWith("State as of"), stateLine(container))
      assert(stateLine(container).contains("refreshed from GitHub"), stateLine(container))
      assertEquals(findAll(container, "library").size, Groups(Contributions.all).size)
      assert(findAll(container, "entry").size >= Contributions.all.size, "every snapshot entry is on the page")
      ()
    }
  }

  test("an answer that arrives after the section is unmounted does not reach it") {
    val github    = Github()
    val container = install(github)
    val root      = mount(container)(ContributionsView())
    val line      = find(container, "state-line")
    val _         = root.unmount()
    github.answer()
    settle(50).map { _ =>
      assertEquals(line.textContent.asInstanceOf[String], "checking GitHub…")
      assertEquals(children(container).size, 0)
      ()
    }
  }

  test("a remount starts the refresh again, and neither mount's subscriptions pile up") {
    val github    = Github()
    val container = install(github)
    val section   = ContributionsView()
    val first     = mount(container)(section)
    assertEquals(github.searched.size, Library.values.size)
    val subscriptions = ReactiveElement.numDynamicSubscriptions(section)
    val _             = first.unmount()
    github.store.clear() // what ten minutes, or a browser that keeps no storage, leaves behind
    val second = mount(container)(section)
    assertEquals(github.searched.size, Library.values.size * 2, "each mount owns its refresh")
    assertEquals(
      ReactiveElement.numDynamicSubscriptions(section),
      subscriptions,
      "the second mount must not leave more subscriptions behind than the first"
    )
    github.answer()
    settle(50).map { _ =>
      assert(stateLine(container).startsWith("State as of"), stateLine(container))
      val _ = second.unmount()
      ()
    }
  }

  // These tests use the rendered controls so a correct options model cannot hide broken wiring.
  List(
    ("separator-option", "Separator: =", "Separator: :", "name = orders", "name: orders"),
    ("nesting-option", "Keep nesting", "Flatten nesting", "database.host = localhost", "database {"),
    (
      "indent-option",
      "Use 4-space indentation",
      "Use 2-space indentation",
      "\n  name = orders",
      "\n    name = orders"
    )
  ).foreach { case (control, initialLabel, clickedLabel, initialText, clickedText) =>
    test(s"coverage: $control changes formatted output and switches back") {
      val container   = install(Github())
      val root        = mount(container)(Playground())
      val (_, output) = panes(container)
      val button      = find(container, control)
      val original    = output.value.asInstanceOf[String]
      val untouched   = List("separator-option", "nesting-option", "indent-option")
        .filter(_ != control)
        .map(name => find(container, name) -> find(container, name).textContent.asInstanceOf[String])
      assert(original.contains(initialText), original)
      assertEquals(button.textContent.asInstanceOf[String], initialLabel)
      assertEquals(button.getAttribute("type").asInstanceOf[String], "button")
      val _       = button.fire("click")
      val changed = output.value.asInstanceOf[String]
      assert(changed.contains(clickedText), changed)
      assert(changed != original, "a switch must change the rendered output")
      assertEquals(button.textContent.asInstanceOf[String], clickedLabel)
      untouched.foreach { case (other, label) => assertEquals(other.textContent.asInstanceOf[String], label) }
      assertEquals(find(container, "formatted-tab").getAttribute("aria-pressed").asInstanceOf[String], "true")
      val _ = button.fire("click")
      assertEquals(output.value.asInstanceOf[String], original)
      assertEquals(button.textContent.asInstanceOf[String], initialLabel)
      val _ = root.unmount()
    }
  }

  test("coverage: tabs expose the selected view and hide the local resolution note") {
    val container       = install(Github())
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    val formattedTab    = find(container, "formatted-tab")
    val resolvedTab     = find(container, "resolved-tab")
    val note            = find(container, "resolution-note")
    val original        = output.value.asInstanceOf[String]
    assertEquals(output.readOnly.asInstanceOf[Boolean], true)
    assert(js.isUndefined(input.readOnly) || !input.readOnly.asInstanceOf[Boolean])
    def selected(resolved: Boolean): Unit = {
      assertEquals(formattedTab.getAttribute("aria-pressed").asInstanceOf[String], (!resolved).toString)
      assertEquals(resolvedTab.getAttribute("aria-pressed").asInstanceOf[String], resolved.toString)
      assertEquals(note.hidden.asInstanceOf[Boolean], !resolved)
      assertEquals(
        findAll(container, "pane-title").last.textContent.asInstanceOf[String],
        if resolved then "Resolved" else "Formatted"
      )
    }
    selected(false)
    val _ = resolvedTab.fire("click")
    selected(true)
    val resolved = output.value.asInstanceOf[String]
    val _        = resolvedTab.fire("click")
    selected(true)
    assertEquals(output.value.asInstanceOf[String], resolved)
    val _ = formattedTab.fire("click")
    selected(false)
    assertEquals(output.value.asInstanceOf[String], original)
    val _ = root.unmount()
  }

  test("coverage: refusal details and help links disappear when valid input settles") {
    val container       = install(Github())
    val root            = mount(container)(Playground())
    val (input, output) = panes(container)
    val status          = find(container, "status")
    assertEquals(status.getAttribute("aria-live").asInstanceOf[String], "polite")
    assertEquals(find(container, "findings").getAttribute("aria-live").asInstanceOf[String], "polite")
    type_(input, "a = [\n")
    settle(250)
      .flatMap { _ =>
        assertEquals(output.value.asInstanceOf[String], "a = [\n")
        assert(status.textContent.asInstanceOf[String].contains("Left unchanged"))
        assert(find(container, "refusal-detail").textContent.asInstanceOf[String].contains("playground"))
        val links = status
          .findAll((n: js.Dynamic) => n.nodeName.asInstanceOf[String] == "A")
          .asInstanceOf[js.Array[js.Dynamic]]
          .toList
        assertEquals(links.size, 1)
        assertEquals(links.head.getAttribute("href").asInstanceOf[String], Status.limitationsPage)
        assertEquals(links.head.target.asInstanceOf[String], "_blank")
        assertEquals(links.head.getAttribute("rel").asInstanceOf[String], "noopener noreferrer")
        type_(input, "a = 1\n")
        settle(250)
      }
      .map { _ =>
        assertEquals(status.textContent.asInstanceOf[String], "Already formatted.")
        assertEquals(findAll(container, "refusal-detail"), Nil)
        assertEquals(
          status
            .findAll((n: js.Dynamic) => n.nodeName.asInstanceOf[String] == "A")
            .asInstanceOf[js.Array[js.Dynamic]]
            .length,
          0
        )
        val _ = root.unmount()
        ()
      }
  }

  test("coverage: partial refresh shows the failed repository and links other recent work") {
    val github = Github(
      Map(
        GitHubApi.searchUrl(Library.Sconfig.repo) -> (
          200,
          """{"items":[{"number":999,"title":"new work","state":"open","pull_request":{"merged_at":null}}]}"""
        ),
        GitHubApi.searchUrl(Library.LightbendConfig.repo) -> (403, "rate limit")
      )
    )
    val container = install(github)
    val root      = mount(container)(ContributionsView())
    assertEquals(find(container, "state-line").getAttribute("aria-live").asInstanceOf[String], "polite")
    github.answer()
    settle(50).map { _ =>
      assert(
        stateLine(container).contains("snapshot; GitHub did not answer for lightbend/config"),
        stateLine(container)
      )
      assertEquals(findAll(container, "library").size, Library.values.size)
      val entries = findAll(container, "entry")
      assertEquals(entries.size, Contributions.all.size + 1)
      val other = entries
        .find(_.textContent.asInstanceOf[String].contains("#999"))
        .getOrElse(fail("the live repository's other recent work is missing"))
      val link = children(other).head
      assertEquals(link.getAttribute("href").asInstanceOf[String], "https://github.com/ekrich/sconfig/pull/999")
      assert(other.textContent.asInstanceOf[String].contains("new work"))
      val failedLibrary = findAll(container, "library")
        .find(node =>
          children(children(node).head).head.getAttribute("href").asInstanceOf[String] ==
            "https://github.com/lightbend/config"
        )
        .getOrElse(fail("the failed repository's snapshot is missing"))
      assertEquals(findAll(failedLibrary, "entry").size, Contributions.all.count(_.library == Library.LightbendConfig))
      val _ = root.unmount()
      ()
    }
  }

  test("coverage: failed searches settle on the shipped snapshot and its badges") {
    val github    = Github(Library.values.toList.map(l => GitHubApi.searchUrl(l.repo) -> (403, "rate limit")).toMap)
    val container = install(github)
    val root      = mount(container)(ContributionsView())
    github.answer()
    settle(50).map { _ =>
      assertEquals(stateLine(container), s"State as of ${Contributions.readOn} (the shipped snapshot).")
      assertEquals(findAll(container, "entry").size, Contributions.all.size)
      val badges = findAll(container, "library").flatMap(findAll(_, "badge"))
      assertEquals(badges.size, Contributions.all.size)
      Contributions.all.foreach { contribution =>
        val entry = findAll(container, "entry")
          .find { node =>
            children(node).head.getAttribute("href").asInstanceOf[String] ==
              s"https://github.com/${contribution.library.repo}/pull/${contribution.number}"
          }
          .getOrElse(fail(s"missing snapshot PR ${contribution.number}"))
        assertEquals(find(entry, "badge").textContent.asInstanceOf[String], contribution.state.label)
      }
      val _ = root.unmount()
      ()
    }
  }
}
