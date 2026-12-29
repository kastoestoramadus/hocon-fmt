package eu.ww86.hoconfmt.site

import com.raquo.laminar.api.L.*

/** The whole page, in the owner's order: what the formatter is in one line and three bullets with
  * a quick start, the playground, the release scope, how to use it, refusals and known limits,
  * and — collapsed by default — the work upstream.
  */
object Page {

  def apply(): HtmlElement =
    div(
      cls := "page",
      headerTag(
        cls := "page-head",
        h1("hocon-fmt"),
        deployStamp(),
        p(cls := "tagline", "hocon-fmt formats HOCON configuration files consistently."),
        ul(
          cls := "tldr",
          li("A file it cannot format is refused, never corrupted: it is left byte for byte as it was."),
          li(
            "The first release covers the JVM core, the cats-effect adapter, the command line, the Java API and the sbt 1.x and Maven plugins."
          ),
          li(a(href := "#playground", "Try it below"), ": the playground runs in your browser.")
        ),
        pre(
          cls := "quick-start",
          code(
            """# check writes nothing
              |cs launch eu.ww86:hocon-fmt-cli_3:0.1.0 -- --check application.conf""".stripMargin
          )
        )
      ),
      Playground(),
      releaseScope(),
      UseIt(),
      releaseRefusals(),
      KnownLimits(),
      ContributionsView(),
      pageFooter()
    )

  private def releaseScope(): HtmlElement =
    sectionTag(
      idAttr := "release-scope",
      cls    := "release-scope",
      h2("What v0.1.0 covers"),
      p(
        "The first release is the JVM core, the cats-effect adapter, the command line, the Java API and the sbt 1.x and Maven plugins. The Gradle plugin follows at the same version. ",
        "Native binaries, npm, PyPI, Mill and sbt 2 plugins follow later."
      )
    )

  private def releaseRefusals(): HtmlElement =
    sectionTag(
      idAttr := "release-refusals",
      cls    := "release-refusals",
      h2("Refusals in this release"),
      p(
        "A file the formatter cannot parse, or cannot prove safe to write, is left alone. ",
        "A JVM corpus check measured on 2026-12-26 refused 67 of 1,257 files (5.3%): ",
        "Lightbend's parser rejects 65 of them too, and 2 are not UTF-8. ",
        "The corpus includes parser test fixtures and non-HOCON .conf files; this is not a production prevalence estimate."
      ),
      p(
        "For example, ",
        code("""include "defaults.conf", zone = "us""""),
        " is an include and a field sharing one line. ",
        "The document engine keeps the include and field on their original line, preserving which value wins. ",
        "The command line and playground use the same engine. ",
        "Refusal never writes or breaks a file. See ",
        a(href := Status.limitationsPage, "docs/limitations.md"),
        "."
      )
    )

  /** The build's mark in the corner: what was deployed and when, from the build rather than the
    * browser. The stylesheet puts it top-right on a desktop and in the flow under the title on a
    * phone, where there is no corner to spare.
    */
  private def deployStamp(): HtmlElement = {
    val stamp = DeployStamp.of(BuildInfo.deploySha, BuildInfo.deployTime)
    span(
      cls := "deploy muted",
      stamp.lead,
      stamp.sha.map { case (short, url) => a(href := url, short) }
    )
  }

  private def pageFooter(): HtmlElement = {
    val version = BuildInfo.version
    val source  = if version.endsWith("-SNAPSHOT") then Repo.url else Repo.tree(s"v$version")
    footerTag(
      cls := "footer",
      span(s"hocon-fmt $version · "),
      a(href := source, "source"),
      " · ",
      a(href := s"${Repo.url}/blob/main/LICENSE", "Apache-2.0"),
      " · ",
      a(href := "https://ww86.eu", "ww86.eu")
    )
  }
}
