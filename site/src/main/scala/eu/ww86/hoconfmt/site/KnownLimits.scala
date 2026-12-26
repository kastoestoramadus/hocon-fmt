package eu.ww86.hoconfmt.site

import com.raquo.laminar.api.L.*

/** The page's "Known limits": the short list of what the formatter does not do, each backed by a
  * reproduction in docs/limitations.md.
  */
object KnownLimits {

  def apply(): HtmlElement =
    sectionTag(
      idAttr := "limits",
      h2("Known limits"),
      ul(
        li(
          "The formatter works on the text of one file: it opens no include, resolves no substitution, and ",
          "refuses a file it cannot parse, such as another program's ",
          code(".conf"),
          "."
        ),
        li(
          "Formatting normalises spacing and separators on purpose, and nested objects with a single field ",
          "flatten to dotted paths."
        ),
        li(
          "A file named ",
          code(".json"),
          " or ",
          code(".properties"),
          " is refused by name: formatting it would write HOCON under another format's name."
        ),
        li(
          "The duplicate report reads one file at a time: it opens no include and resolves no ",
          "substitution, so it stays silent where either could still matter."
        )
      ),
      p(
        "Every one of these, with reproductions and the inputs they hit: ",
        a(href := Status.limitationsPage, "docs/limitations.md"),
        "."
      )
    )
}
