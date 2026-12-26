# hocon-fmt 0.1.0

The first release: a formatter for HOCON that keeps what it cannot format, on the JVM. It runs
from sbt, Gradle or Maven, from the command line, or from a library, and every channel makes the
same decision about a file.

## What is in it

| artifact | for | how |
|---|---|---|
| `eu.ww86:sbt-hocon-fmt` | sbt builds | `addSbtPlugin("eu.ww86" % "sbt-hocon-fmt" % "0.1.0")` |
| `eu.ww86.hocon-fmt` (Gradle Plugin Portal) | Gradle builds | `plugins { id("eu.ww86.hocon-fmt") version "0.1.0" }`; `hoconFormat` rewrites, `hoconFormatCheck` fails on an unformatted file and runs as part of `check` |
| `eu.ww86:hocon-fmt-maven-plugin` | Maven builds | the `<plugin>` with groupId `eu.ww86` and version `0.1.0`; `mvn hocon-fmt:format` rewrites, `check` binds to `verify` |
| `eu.ww86:hocon-fmt-cli_3` | the command line on the JVM | `cs launch eu.ww86:hocon-fmt-cli_3:0.1.0 -- --check <paths>`; `--stdin`, exit codes; Java 17 or newer |
| `eu.ww86:hocon-fmt-core_3` | Scala 3 libraries | `Verdict.of(bytes)`: a pure decision, no effects, no file access |
| `eu.ww86:hocon-fmt-java-api` | Java and Kotlin | `HoconFmt.checkFile(path)`, JSpecify `@NullMarked` |
| `eu.ww86:hocon-fmt-cats_3` | cats-effect applications | the file operations the CLI uses |

## What it formats

A `.conf` or `.hocon` file in a directory that is walked, or a file named on the command line —
which is formatted whatever its extension, unless it is `.json` or `.properties`. The default style
is `key = value`, nested objects flattened to path keys (`a { b = 1 }` becomes `a.b = 1`), and no
extra indentation for nested objects. `.hocon-fmt.conf` in the file's directory or above it, up to
the directory holding `.git`, can set `separator`, `double-indent`, `simplify-nested-objects`,
`fail-on-duplicates` and `fail-on-refusal`; a flag on the command line beats the file, and an
unknown key is an error, never ignored.

Only the layout changes: separators, indentation, blank lines, commas at the end of a line. Comments,
values, numbers, strings, substitutions and includes keep their spelling, and duplicate definitions
stay where they are.

## Refusing rather than corrupting

A file the formatter will not format is **refused**: reported with the reason, left byte for byte
untouched, and it does not fail the run by default (see fail-on-refusal). A `.conf` file that is not
HOCON at all, a file that is
not UTF-8, a `.json` file, and a file whose output would not parse again or would lose a comment or
an include all end that way. The name is the one
the file is known by: a symlink is followed first, so a `.json` alias of a `.conf` target is
formatted, and a `.conf` alias of a `.json` target is refused — tell us if you need a link's own
name to decide instead. A file that cannot be *read or written* is a different thing:
`cannot read <path>: <reason>` on stderr and exit code 2, so a typo in a CI path cannot pass
silently.

`--check` writes nothing and exits 1 when a file needs formatting; `format` rewrites only the files
whose text differs, as UTF-8. The library and the plugins act on the same `Verdict`: a refusal is
a value, never a write, and never a failed build unless a fail-on policy asks for it, as
`fail-on-refusal` and `fail-on-duplicates` do.

## Known limits, in full in [limitations](../limitations.md)

- **What is refused in practice**: 67 of 1,257 `.conf` files from 24 public repositories (2026-12-26);
  Lightbend's parser rejects 65 of them too, and 2 are not UTF-8.
- **CRLF files**: a line that ends in a comment keeps `\r\n` while the others get `\n`.
- Several blank lines become one. A definition a later one replaces is reported as a warning (failing
  the run only with `fail-on-duplicates`).
- **Deep input is bounded before it is parsed**: input with more than 80 simultaneous opening
  `{` or `[` delimiters in code, a dotted key path over 120 segments, or total report work
  above 300,000 units is refused.
  Each definition costs its squared flattened path length, including array levels. The corpus
  maximum is 26,725 units, 11.2 times below the budget. This bounds report key-path work only;
  [sconfig parsing and Native memory costs](../limitations.md#long-dotted-key-paths) remain.
- Scala.js is not in this release; a `.json` and `.properties` file is refused under any platform,
  because formatting it would write HOCON under the name it has. The refusal is by the name the
  file is known by, so a symlink's target name decides (see above).

## The sbt plugin

```scala
// project/plugins.sbt
addSbtPlugin("eu.ww86" % "sbt-hocon-fmt" % "0.1.0")
```

| key | |
|---|---|
| `hoconFormat` | rewrite the files that are not formatted |
| `hoconFormatCheck` | fail if any file is not formatted |
| `hoconFormatSources` | the files; default `*.conf` and `*.hocon` in the Compile and Test resource directories |

```scala
hoconFormatSources := (baseDirectory.value / "conf" ** "*.conf").get
```

Neither task is wired into `test` or `compile`; add `hoconFormatCheck` to CI explicitly. The
plugin resolves `eu.ww86:hocon-fmt-java-api` and its transitive core in an isolated class loader,
apart from sbt's own Scala 2.12 library. This release was tried as a user would: in an sbt build
resolving only from a private repository, `hoconFormatCheck` failed naming the file,
`hoconFormat` rewrote it, and the second check passed.

## Not in this release

The sbt 2 flavour of the plugin (built and tested, published after this release); the Mill plugin
(wave 2: tested on Mill 1.1.4 and 1.1.10, excluded from the first publish selection); the Scala.js
and Scala Native artifacts of the core and its adapters and the zio adapter (wave 2); the native
binaries, the PyPI wheels and the npm package (wave 2). The pre-commit hooks are not a published
thing here: they are used from this git repository, running the native binary. They ship in wave
2, since they pin PyPI and npm versions published only then. Until then the command line on the
JVM is the only CLI channel.
