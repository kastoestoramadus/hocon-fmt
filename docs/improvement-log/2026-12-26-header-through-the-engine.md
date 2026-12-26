# A header is formatted like the rest of the file

The comments a file opens with used to be taken verbatim before the parse, because the resolving
render dropped a comment above a blank line. The document engine keeps it, so `Preamble` is gone.

Compared on the 1,016 distinct corpus files that format (JVM, sconfig 2.2.0): 545 of the 1,078
distinct files have such a header, 9 outputs change, all in whitespace of the header: trailing
spaces, repeated blank lines, indentation. No comment changes and no file is newly refused.

**Look at again before a release:** nothing.
