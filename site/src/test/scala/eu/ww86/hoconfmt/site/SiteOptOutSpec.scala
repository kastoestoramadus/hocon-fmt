package eu.ww86.hoconfmt.site

import scala.scalajs.js

class SiteOptOutSpec extends munit.FunSuite {

  // `site/build` copies these resources into the Pages output byte for byte (see build.sbt),
  // so the test reads the sources `sbt site/test` can reach without a prior `site/build`.
  def read(path: String): String =
    js.Dynamic.global.require("fs").readFileSync(path, "utf8").asInstanceOf[String]

  def htmlPages(dir: String): List[String] = {
    val fs    = js.Dynamic.global.require("fs")
    val names = fs.readdirSync(dir).asInstanceOf[js.Array[String]].toList
    names.flatMap { name =>
      val path = s"$dir/$name"
      if (fs.statSync(path).isDirectory().asInstanceOf[Boolean]) htmlPages(path)
      else if (name.endsWith(".html")) List(path)
      else Nil
    }
  }

  val tdmMeta = """<meta\s+name="tdm-reservation"\s+content="1"\s*/?>""".r

  // The AI and training crawlers the owner opted out site-wide (2027-01-01); PerplexityBot is
  // deliberately not in this list.
  val aiCrawlers = List(
    "GPTBot",
    "ChatGPT-User",
    "CCBot",
    "ClaudeBot",
    "Claude-User",
    "Google-Extended",
    "Bytespider",
    "Amazonbot",
    "meta-externalagent"
  )

  def robotsGroups(text: String): List[(List[String], List[String])] = {
    val lines = text
      .split("\n")
      .toList
      .map(_.trim)
      .filter(line => line.nonEmpty && !line.startsWith("#"))
    val start: List[(List[String], List[String])] = Nil
    lines.foldLeft(start) { case (groups, line) =>
      val agent = "(?i)^user-agent:\\s*(.+)$".r.unapplySeq(line)
      agent match {
        case Some(List(name: String)) =>
          groups.lastOption match {
            case Some((agents, rules)) if rules.isEmpty =>
              groups.init :+ ((agents :+ name, rules))
            case _ =>
              groups :+ ((List(name), Nil))
          }
        case _ =>
          groups.lastOption match {
            case Some((agents, rules)) => groups.init :+ ((agents, rules :+ line))
            case None                  => groups
          }
      }
    }
  }

  test("every published HTML page carries the TDM reservation meta") {
    val pages = htmlPages("site/src/main/resources")
    assert(pages.nonEmpty, "no HTML pages found under site/src/main/resources")
    assert(pages.contains("site/src/main/resources/index.html"), pages.mkString(", "))
    pages.foreach { page =>
      assert(tdmMeta.findFirstIn(read(page)).isDefined, s"$page: no tdm-reservation meta with content 1")
    }
  }

  test("robots.txt allows general traffic and disallows each AI crawler") {
    val groups  = robotsGroups(read("site/src/main/resources/robots.txt"))
    val general = groups.find { case (agents, _) => agents.contains("*") }
    assertEquals(general.map(_._2).getOrElse(fail("no User-agent: * group in robots.txt")), List("Allow: /"))
    aiCrawlers.foreach { agent =>
      val group = groups.find { case (agents, _) => agents.contains(agent) }
      group match {
        case Some((_, rules)) => assertEquals(rules, List("Disallow: /"), agent)
        case None             => fail(s"no robots.txt group for $agent")
      }
    }
    val allAgents = groups.flatMap(_._1)
    assert(!allAgents.contains("PerplexityBot"), "PerplexityBot must not be disallowed")
  }

  test("the site build copies the page and robots.txt into the Pages output") {
    val build = read("build.sbt")
    assert(build.contains("out / \"index.html\""), "build.sbt does not write index.html to the site output")
    assert(build.contains("out / \"robots.txt\""), "build.sbt does not write robots.txt to the site output")
  }
}
