# Usage

Every channel runs the same formatter and follows the same rules:

- **format** rewrites only files whose formatted text differs, as UTF-8.
- **check** writes nothing, names every unformatted file, and then fails.
- A file the formatter **refuses** (not HOCON, not UTF-8, or hit by a
  [known sconfig defect](limitations.md)) is reported with the reason and left byte-for-byte
  untouched. By default a refusal does not fail a file run, preserving compatibility with mixed
  directories containing configs for other tools. `--fail-on-refusal` opts into exit 1 for any
  selected refused file, in both format and check mode.
- A file that cannot be **read** — missing, or refused by the filesystem — is a different thing
  from a refusal of its content: the run reports `cannot read <path>: <reason>` on stderr and
  exits 2, as a usage error does, so a typo in a CI script's path cannot pass silently. The
  files it could read are still examined. A failed write similarly reports `cannot write <path>: <reason>`
  on stderr and exits 2; other files are still processed.
- Where a key is defined more than once, the later definition wins and the earlier one never takes
  effect; the CLI and every plugin say so as a warning. It changes nothing that is written and no exit code, unless
  `--fail-on-duplicates` asks for it — [the duplicate report](#the-duplicate-report).

Library adapters expose refusals to the caller: the ZIO adapter uses a typed error for a
single operation and a per-file outcome for a streamed check, so the application controls its
run policy.

All JVM channels need Java 17 or newer, as Scala 3.9 does.

## Command line

```
hocon-fmt [--check] [--separator =|:] [--config <file>] [--fail-on-duplicates] [--fail-on-refusal] <path>...
hocon-fmt --stdin [--stdin-filename <name>] [--fail-on-duplicates] [--fail-on-refusal]
hocon-fmt --version
```

A directory argument is walked for `*.conf` and `*.hocon`, as prettier and ruff walk: hidden
entries and what `.gitignore` excludes are skipped, and a symlinked directory is not followed. The
ignores are the `.gitignore` files from the checkout root — the directory holding `.git`, where
the walk up stops, as the style lookup does — down to the argument and below, with a deeper
file's match beating a shallower one's; like prettier and ruff, the walk reads those files and
not `core.excludesFile` or `.git/info/exclude`. A file named outright is examined even when
ignored: the user typed that path, so it is not walked. So a repository needs no `git ls-files`
pipeline; `hocon-fmt --check src/` is enough.

| exit code | meaning |
|---|---|
| 0 | no failing condition under the chosen policy |
| 1 | `--check` found a change, stdin was refused, a refusal met `fail-on-refusal`, or a finding met `fail-on-duplicates` |
| 2 | the arguments could not be parsed, a file could not be read or written, a config file could not be read or trusted, or stdin could not be read |

Exit conditions compose with OR: an I/O, usage or configuration error takes precedence as 2;
otherwise any enabled failing condition gives 1; otherwise the run gives 0. Clearing one failure
policy leaves the other active. A green `--check` means **no failing condition under the chosen
policy**, and does not promise that every file was formatted. The CLI summary counts skipped
(refused) files visibly, including when they do not fail the run. The summary line is omitted when no files are refused.

### Fail on refusal

`fail-on-refusal` defaults to `false`. Enable it with `--fail-on-refusal`, or in `.hocon-fmt.conf`:

```hocon
fail-on-refusal = true
```

`--no-fail-on-refusal` explicitly overrides a repository's `true`. Refused files are never
written under either policy; other selected files are still processed. This policy concerns
selected files, so ignored files and directory entries outside the file filters do not count.
Strict policy includes name-based refusals such as `OtherFormat`: explicitly selected `.json`
and `.properties` files fail even when their content would parse as HOCON, and remain untouched.
Selected `.conf`, `.hocon` or other filenames that cannot be parsed or formatted also fail.
Without the option these refusals retain exit 0 unless another failing condition applies.
Default directory filters still select only `.conf` and `.hocon`; other extensions count only
when selected explicitly or through custom plugin sources.

Stdin refusals always exit 1, even with `--no-fail-on-refusal`.

`--stdin` reads UTF-8 until EOF and writes only the formatted text to stdout, without a
summary. Already formatted input is returned unchanged. A refusal writes nothing to stdout,
prints the reason to stderr, and exits 1 so an editor can keep its original buffer.
`--stdin-filename` supplies a name for diagnostics only; it does not access that file.
Do not combine stdin mode with file arguments or `--check`.

```sh
hocon-fmt --stdin --stdin-filename application.conf < input.conf > output.conf
hocon-fmt --version
```

### JSON run reports

`--report <path>` writes a UTF-8 JSON report to that path. `--report -` writes only JSON to
stdout and sends the usual human report to stderr. Reports use exactly this schema, with
all five fields present even when the counts and arrays are empty:

```json
{"version":"0.1.0","checked":2,"changed":1,"refused":[{"path":"data.json","reason":"OtherFormat: a JSON file, and hocon-fmt formats HOCON only"}],"failed":[]}
```

- `version` is the formatter version.
- `checked` counts distinct selected file outcomes after canonical-path deduplication, including
  unavailable explicitly selected files. Unreadable directories appear in `failed` without adding
  a selected file; a config error does not count its config as an extra selected file.
- `changed` counts files that would change under `--check`, or were actually rewritten in format
  mode. It is zero when configuration errors stop formatting before any selected file is examined.
- `refused` contains each refused file's path and full reason, prefixed by its refusal kind.
- `failed` contains file I/O and configuration errors, with a path and full message. Configuration
  failures are recorded without reading or writing the selected files.

Diagnostic arrays are sorted by path; report generation adds no timestamps, host details or
configuration fields. Reports preserve formatting decisions, writes and exit policies. A report
file may replace an earlier report, but cannot replace a selected input or active configuration
file. If report output fails, the CLI prints `cannot write report` to stderr and retains the
formatting exit code; report-output errors are diagnostics about report delivery. Keep the report
outside the walked tree or give it a non-HOCON name: a `.conf` or `.hocon` report inside a walked
directory is picked up by the next run.

Stdin can write a report file while preserving its formatted stdout. It counts as one input under
`--stdin-filename` (or `<stdin>`). `--stdin --report -` is a usage error because formatted text
already occupies stdout. `--version` cannot be combined with `--report`.

```sh
hocon-fmt --check --report report.json config/
hocon-fmt --check --fail-on-refusal --report - application.conf
hocon-fmt --stdin --stdin-filename application.conf --report report.json < input.conf
```

## Style: the separator and friends

The default style writes `key = value`. Three choices are yours to make, from the command line
or from a style file kept in the repository, so nobody has to pass flags on every run:

| flag | meaning |
|---|---|
| `--separator =\|:` | the token between a key and its value; `=` is the default |
| `--double-indent`, `--no-double-indent` | indent the contents of nested objects four spaces |
| `--simplify-nested-objects`, `--no-simplify-nested-objects` | flatten nested objects to path keys (the default), or keep the braces |
| `--config <file>` | read the style from this file instead of the one found for each file |

The style file is `.hocon-fmt.conf`, written in HOCON, and looked up in the formatted file's
directory and its parents, stopping at the first one found or at a directory containing `.git`,
so a style from outside a checkout does not reach in. The file above pins a repository that
wants the `:` spelling:

```hocon
# .hocon-fmt.conf
separator = ":"
double-indent = false
simplify-nested-objects = true
```

Precedence is **flag > config file > default**, field by field: a flag left off leaves the file
in charge of that one choice. An unknown key or a mistyped value is an error naming the file and
the key, and the run stops with exit 2 before any file is touched. A style file exceeding the
[80-level nesting limit](limitations.md#excessive-nesting) also stops the run with exit 2 and a
single-line error naming the file. Dotted style-file paths are outside that lexical limit;
if parsing or reporting their invalid values exhausts the stack, the run likewise exits 2
with `<file>: input nesting exceeds available stack capacity`, before touching selected files
(checked on the JVM; see [limitations](limitations.md#excessive-nesting) for the platforms not run).
`--stdin` applies the flags but does no lookup, keeping the
promise that `--stdin-filename` reads nothing.

```sh
hocon-fmt --separator : application.conf   # one file, the : spelling
git ls-files '*.conf' | xargs hocon-fmt --check   # the repository, each file styled by its .hocon-fmt.conf
```

The build-tool plugins use per-file repository options with explicit plugin overrides; see
[Repository options in build tools](#repository-options-in-build-tools).

`--version` prints the build version shared by all CLI runtimes and needs no input.

### The duplicate report

A key defined more than once resolves to its later definition: the earlier one, its text dropped
from the formatted file, takes no effect. The CLI points at both lines where it sees them:

```
config/application.conf:12: akka.logging-filter defined again at line 21; the earlier value never takes effect
```

Findings are warnings. They are printed in `format`, `--check` and `--stdin` runs (on stderr in
stdin mode, which keeps stdout the formatted text alone) and change nothing that is written. By
default they change no exit code either. A file that needs formatting still fails `--check`;
a refusal follows the independently selected refusal policy. `--fail-on-duplicates` makes any
finding fail the run with exit 1, and `--no-fail-on-duplicates` clears it again; a repository can ask for the failure in its
`.hocon-fmt.conf`:

```hocon
fail-on-duplicates = true
```

If the document traversal cannot read the file, the CLI prints
`WARNING: duplicate report could not run for <file>: <reason>`. This warning changes no exit
code; the formatting verdict still decides whether the file can be written.

Not every repeated path is a finding. The `x = "default"` then `x = ${?ENV}` idiom is not: the
earlier value is what an unset variable leaves standing. Neither is an object defined twice, which
merges, nor a later definition that holds a substitution, whose unresolved merge may still reach
the earlier value — see [what the report does not
claim](limitations.md#what-the-duplicate-report-does-not-claim).

Three builds of the same program:

| build | get it | start-up per run* |
|---|---|---|
| native binary | `pipx install hocon-fmt`, or `hocon-fmt-<os>-<arch>` from a GitHub release | 31 ms |
| Node | `npx hocon-fmt` | 140 ms |
| JVM | `cs launch eu.ww86:hocon-fmt-cli_3:0.1.0 -- <args>`; `sbt "cliJVM/run <args>"` from a checkout | 720 ms |

\* `--check` on one small file, averaged over 10 runs on one Linux machine.

At v0.1.0 only the JVM build is published; the native binary and the Node build follow in wave 2,
so `pipx`, the GitHub release and `npx` name where they will land.

No launcher script ships with the JVM artifact; it is a jar whose manifest names
`eu.ww86.hoconfmt.CmdApi`, so coursier runs it (`cs launch`, above) or `java -cp <classpath>
eu.ww86.hoconfmt.CmdApi <args>` does, with the classpath from `cs fetch --classpath
eu.ww86:hocon-fmt-cli_3:<version>`.

## cats-effect library

`hocon-fmt-cats` supplies file operations on the JVM, Scala.js under Node and Scala Native.
Use `"eu.ww86" %% "hocon-fmt-cats" % "0.1.0"` on the JVM. v0.1.0 publishes the JVM artifact only; once
a release carries the Scala.js and Native ones, use `%%%` in a cross-project.
Node applications also supply one `java.time` implementation, for example
`"org.ekrich" %%% "sjavatime" % "1.5.0"`; cats-effect already supplies one on Native.

```scala
import cats.effect.IO
import fs2.Stream
import fs2.io.file.Path
import eu.ww86.hoconfmt.interop.cats.FileFormatter

val formatter = FileFormatter[IO]
val file = Path("application.conf")
val verdict = formatter.verdict(file)          // IO[Verdict], strictly decoded from bytes
val outcome = formatter.format(file)          // IO[FormatOutcome]
val checked = Stream.emits(List(file)).covary[IO].through(formatter.check)
val required = formatter.formatOrRaise(file)   // refusal raised as FormatRefusedException
```

The API works with any `F[_]: Async` and `Files[F]`. `format` returns `Formatted`,
`AlreadyFormatted` or `Refused(refusal)`. Checks emit `(Path, Verdict)` pairs without writing.
IO errors use the effect's error channel; refusals stay values unless `formatOrRaise` is used,
whose exception carries the original `Refusal` in `.refusal`.

Formatting stages the complete output in a managed temporary directory beside the original,
then atomically replaces the original; a failed or cancelled staged write leaves the original
intact and cleans up staging. The staged file is only renamed over the original when it can be
given the original's owner, group and every mode bit, setgid included, and when both the file and
its directory can be written; otherwise the formatted text is written in place, which keeps the
file but loses the crash-atomicity of the rename. Symlinks are followed. A replacement is a new
file, so other hard links keep the old content; an in-place write keeps them too. Calls on the same
file must be serialised; `distinctPaths` canonicalises and deduplicates a list before parallel work.

## Try and Future

The core needs neither cats-effect nor fs2: `Verdict.of(bytes)` is a pure decision —
`NeedsFormatting(text)`, `AlreadyFormatted` or `Refused(refusal)` — and only `hocon-fmt-core` has
to be on the classpath. A caller whose channel carries values, not effects, lifts a refusal into
the one `FormatRefusedException`, which carries the typed `Refusal` in `.refusal`:

```scala
import scala.util.{Failure, Success, Try}
import eu.ww86.hoconfmt.{FormatRefusedException, Verdict}

val bytes: Array[Byte] = ??? // the file's content
val formatted: Try[String] = Try(Verdict.of(bytes)).flatMap {
  case Verdict.NeedsFormatting(text) => Success(text)
  case Verdict.AlreadyFormatted      => Success(String(bytes, UTF_8))
  case Verdict.Refused(refusal)      => Failure(FormatRefusedException(refusal))
}
```

```scala
import scala.concurrent.Future
import eu.ww86.hoconfmt.{FormatRefusedException, Verdict}

val formatted: Future[String] = Future(Verdict.of(bytes)).flatMap {
  case Verdict.NeedsFormatting(text) => Future.successful(text)
  case Verdict.AlreadyFormatted      => Future.successful(String(bytes, UTF_8))
  case Verdict.Refused(refusal)      => Future.failed(FormatRefusedException(refusal))
}
```

Both recipes are compiled in `TryAndFutureSpec`. Nothing refuses on its own: `Verdict` is a value,
and `FormatRefusedException` exists only where a caller or an adapter raises it — the same type the
Java API's `formatOrThrow` and the cats adapter raise.

## Java and Kotlin

`eu.ww86:hocon-fmt-java-api` puts the same core behind types the JVM speaks natively: static
methods on `eu.ww86.hoconfmt.java.HoconFmt` return a `Verdict` that is a sealed interface of records —
`AlreadyFormatted`, `NeedsFormatting(formatted)` and `Refused(kind, reason)` — with a `RefusalKind`
constant per core `Refusal` case. The mirror exists because Scala 3 writes sealed-ness to TASTy and
not to the class file, so no Java compiler can switch over the core's enum exhaustively; the mirror
can, on Java 21. Nothing accepts or returns null: the package is JSpecify `@NullMarked`, which
Kotlin enforces as compile errors.

```java
import eu.ww86.hoconfmt.java.HoconFmt;
import eu.ww86.hoconfmt.java.RefusalKind;
import eu.ww86.hoconfmt.java.Verdict;

Verdict verdict = HoconFmt.checkFile(path);
if (verdict instanceof Verdict.NeedsFormatting needed) {
    System.out.println("Run me to rewrite " + path);
} else if (verdict instanceof Verdict.Refused refused
        && refused.kind() == RefusalKind.NotHocon) {
    logger.warn("Leaving {} alone: {}", path, refused.reason());
}
```

```kotlin
val verdict = HoconFmt.checkFile(path)
val shape = when (verdict) {
    is Verdict.AlreadyFormatted -> "$path is formatted"
    is Verdict.NeedsFormatting -> "would become: ${verdict.formatted()}"
    is Verdict.Refused -> "leaving alone: ${verdict.reason()}"
}
println(shape)
```

`check` judges text or bytes, `checkFile` a path, `formatFile` rewrites a file only when the
formatted text differs — Gradle, Maven, sbt and Mill use this same file operation — and
`formatOrThrow` raises the core's
`FormatRefusedException` for callers that prefer an exception. Both compilers hold the caller to
the full set: the Kotlin `when` above is value-used with no `else`, and a Java 21 `switch` needs
no `default`; a missing branch is a compile error, not a run-time surprise. Over the core's own
enum Kotlin is worse than unchecked — a `when` missing a branch compiles and then throws
`NoWhenBranchMatchedException` at run time — which is the trap the mirror removes. On Java 17
every outcome is an `instanceof` away.

`formatFile` resolves symlinks first and retains the link. It stages complete UTF-8 output beside
the target and atomically replaces it only when the file and directory are writable and the
staged owner, group and all mode bits (setuid, setgid and sticky included) match after readback.
When identity cannot be proved, or the directory is unwritable, it writes in place; that fallback
retains the inode but cannot offer crash-atomicity. A staging failure leaves the original intact
and removes the temporary file; an unsupported atomic move is an I/O error. Refused and already
formatted files retain both their bytes and modification time. Atomic replacement leaves other
hard links on the old content; an in-place write updates them too. Serialise calls and avoid
concurrent edits to the same file. Mill uses this same Java API write operation through an isolated loader.

sbt builds and publishes the artifact (`eu.ww86:hocon-fmt-java-api`, no `_3` suffix — it is plain
Java) over the same sources the standalone Gradle build in `java-api/` tests: `sbt javaApi/publishM2`
puts it in Maven Local for development, and releases carry it to Maven Central with a POM that
pulls in the core and jspecify. A consumer declares only
`implementation("eu.ww86:hocon-fmt-java-api:0.1.0")`.

The Java API also exposes `FormatOptions` and `DuplicateReport` as JSpecify-marked records.
`HoconFmt.check(text, name, options)` uses explicit options;
`parseOptions(text, name)` reuses the core's config parser. `optionsFor(path, overrides)` reads
the repository config and applies a `Map<String, String>` of explicitly supplied CLI-named keys.
`inspectFile(path, overrides, write)` reads the source once and returns an `Inspection` holding
its verdict, original duplicate report and effective options. Callers decide how warnings fail
their run; `failsOnDuplicates()` applies the repository policy. A report's `failure()` is an
`Optional<String>` and must be surfaced instead of treating it as zero findings.

```java
var inspection = HoconFmt.inspectFile(path, Map.of("fail-on-duplicates", "true"), false);
inspection.report().findings().forEach(finding -> logger.warn(finding.warning()));
inspection.report().failure().ifPresent(logger::warn);
if (inspection.failsOnDuplicates()) throw new IllegalStateException("Dead duplicate definitions");
if (inspection.failsOnRefusal()) throw new IllegalStateException("Formatting refused");
```

## pre-commit

The hooks ship in wave 2: they pin PyPI and npm versions published only then.

```yaml
repos:
  - repo: https://github.com/kastoestoramadus/hocon-fmt
    rev: v0.1.0
    hooks:
      - id: hocon-fmt            # rewrites files; the commit stops so you can stage them
        args: [--fail-on-refusal] # optional: also fail when a selected file is refused
      # - id: hocon-fmt-check    # or only report
```

The hooks run the native binary, installed from the `hocon-fmt` wheel as ruff's hooks
install ruff, so they need nothing but the Python pre-commit already runs on. Where there is no
native build, such as Windows, use `hocon-fmt-node` and `hocon-fmt-check-node`, which
run the Node build. On 20 files a hook run takes about 155 ms native against 290 ms on Node, and
its environment is 29 MB against 233 MB, mostly the Node that pre-commit downloads.

All four hooks accept `--fail-on-refusal` and `--no-fail-on-refusal` in `args`, and also read the
repository's `fail-on-refusal` key. The default is false; strict checks still leave refused bytes
untouched.

## Repository options in build tools

Every plugin discovers `.hocon-fmt.conf` from each formatted file's directory upwards,
including the first directory holding `.git` (a directory or a worktree's file), and stops there.
The nearest config wins. Invalid UTF-8, unknown keys and invalid values fail the task with the
config's name; an explicit setting with an unusable value fails it naming the setting and the
value. Only explicit plugin settings override it; an unset setting preserves the repository value,
then the formatter default.

| CLI/config name | sbt key (`Option`) | Gradle property | Maven parameter / system property |
|---|---|---|---|
| `separator` | `hoconSeparator` | `separator` | `separator` / `hocon-fmt.separator` |
| `double-indent` | `hoconDoubleIndent` | `doubleIndent` | `double-indent` / `hocon-fmt.double-indent` |
| `simplify-nested-objects` | `hoconSimplifyNestedObjects` | `simplifyNestedObjects` | `simplify-nested-objects` / `hocon-fmt.simplify-nested-objects` |
| `fail-on-duplicates` | `hoconFailOnDuplicates` | `failOnDuplicates` | `fail-on-duplicates` / `hocon-fmt.fail-on-duplicates` |
| `fail-on-refusal` | `hoconFailOnRefusal` | `failOnRefusal` | `fail-on-refusal` / `hocon-fmt.fail-on-refusal` |

Mill accepts these names as arguments to both commands: `--separator :`,
`--double-indent true`, `--simplify-nested-objects false`, `--fail-on-duplicates true`,
`--fail-on-refusal true` (or `false` to clear it).
Boolean arguments take a value, so `false` explicitly overrides a repository's `true`.

All plugins warn about dead duplicate definitions using the original text, before formatting
removes them. Both format and check fail on findings only when `fail-on-duplicates` is true;
format still writes the same output, as the CLI does. A report failure is a warning rather than
an empty successful report. Both tasks also fail on refusals when `fail-on-refusal` is true,
and leave those files untouched. Both policies default to false and are independent.

```scala
// sbt: each aggregated project keeps its own settings
hoconSeparator := Some(":")
hoconFailOnDuplicates := Some(true)
hoconFailOnRefusal := Some(true)
```

```kotlin
// Gradle: these properties are unset by default
hoconFormatter {
    separator.set(":")
    failOnDuplicates.set(true)
    failOnRefusal.set(true)
}
```

```xml
<!-- Maven plugin configuration -->
<configuration>
  <separator>:</separator>
  <double-indent>true</double-indent>
  <fail-on-duplicates>true</fail-on-duplicates>
  <fail-on-refusal>true</fail-on-refusal>
</configuration>
```

```sh
./mill app.hoconFormat --separator : --fail-on-duplicates true --fail-on-refusal true
mvn hocon-fmt:check -Dhocon-fmt.fail-on-duplicates=true -Dhocon-fmt.fail-on-refusal=true
```

Gradle tracks ancestor config files as check inputs, including absent files, up to the directory
holding `.git` where the lookup stops, so adding, deleting or editing a config the formatter reads
invalidates an up-to-date check. `scripts/plugin-parity.sh` runs the shared fixture through the CLI
and scripted, TestKit, invoker and both supported Mill test hosts.

## sbt

```scala
// project/plugins.sbt
addSbtPlugin("eu.ww86" % "sbt-hocon-fmt" % "0.1.0")
```

| key | |
|---|---|
| `hoconFormat` | rewrite the files that are not formatted |
| `hoconFormatCheck` | fail if any file is not formatted |
| `hoconFormatSources` | the files; default `*.conf` and `*.hocon` in the Compile and Test resource directories |

Run in a project, a task covers that project and the projects it aggregates, so running it at the
root covers the build, and a resource directory two projects share is examined once. The projects
sharing a file must agree on their explicit HOCON settings: when they differ, the task fails naming
the projects rather than silently formatting with one project's. Neither task is wired into `test`
or `compile`, as with sbt-scalafmt; add `hoconFormatCheck` to CI explicitly.

```scala
hoconFormatSources := (baseDirectory.value / "conf" ** "*.conf").get
```

The plugin resolves `eu.ww86:hocon-fmt-java-api` and its transitive core in an isolated
class loader, apart from the build's own Scala runtime. It sends the original bytes to the API;
invalid UTF-8 and other refused files are reported and left untouched.

### sbt 2

The same artifact cross-builds for sbt 2 (built and tested in CI; the release workflow publishes
only the sbt 1 flavour for now, so the `_sbt2_3` flavour is not on Maven Central yet and
`addSbtPlugin` resolves it only once it is published). The keys and behaviour are the same. sbt 2 loads plugins with Scala
3.8, so nothing of this plugin links against the core's Scala 3.9: the formatter is still
resolved at run time and loaded in a class loader whose parent is the JDK's, and neither the
build's Scala library nor sbt's own is on the worker classpath. Tasks are declared `uncached`,
which sbt 2 requires of a task whose result holds a file, and the sbt 2 flavour has its own
scripted suites, `sbt-hocon-fmt2` (`sbt sbt2PluginTest`), mirroring the sbt 1.x ones.

One override needs the sbt 2 spelling: the `hoconFormatSources` example above loads on sbt 1
only, and on sbt 2 it fails twice. As written, Scala 3 rejects the missing call parentheses
("method get in class PathFinder must be called with () argument"); add the `()` and sbt 2
refuses to cache the task ("java.io.File and Path are not valid output types for a cached
task"). The form that loads is
`hoconFormatSources := Def.uncached((baseDirectory.value / "conf" ** "*.conf").get())`.

## Gradle

The Gradle plugin is not on the Plugin Portal yet: it follows v0.1.0 at the same version.
Until then, publish it from a checkout as the [README](../README.md#try-it-from-a-checkout) shows.

```kotlin
plugins {
    id("eu.ww86.hocon-fmt") version "0.1.1-SNAPSHOT"
}
repositories { mavenLocal(); mavenCentral() } // the plugin resolves the formatter through the project

hoconFormatter {
    source.setFrom(fileTree("config") { include("**/*.conf") }) // default: *.conf and *.hocon under src
}
```

`hoconFormat` rewrites; `hoconFormatCheck` fails on an unformatted file and runs as part of
`check`. Both are configuration-cache compatible, and the check is up to date while neither the
files nor the formatter change. To pin another formatter version:
`dependencies { hoconFormatter("eu.ww86:hocon-fmt-java-api:<version>") }`; the plugin calls the Java
API, and the core comes with it, so naming the core alone would leave the worker without its entry point.

## Mill

**Second-wave plugin: tested on Mill 1.1.4 and 1.1.10; excluded from the first publish selection.**
The plugin loads the Java API and its Scala runtime separately, so Mill 1.1.x never reads core's Scala 3.9 TASTy.

```scala
//| mvnDeps:
//| - eu.ww86::mill-hocon-fmt::0.1.1-SNAPSHOT
package build

import mill.*, javalib.*
import eu.ww86.hoconfmt.mill.HoconFormatterModule

object app extends JavaModule, HoconFormatterModule {
  object test extends JavaTests, TestModule.Junit5, HoconFormatterModule
}
```

`./mill __.hoconFormat` rewrites; `./mill __.hoconFormatCheck` fails on an unformatted file. Mill
1.1.4 or newer. The trait covers the module it is mixed into, so a test module needs it too.
`hoconFormatSources`, the module's `resources` by default, lists directories to search for
`*.conf` and `*.hocon`, or single files:

```scala
override def hoconFormatSources = Task.Sources("conf")
```

## Maven

```xml
<plugin>
  <groupId>eu.ww86</groupId>
  <artifactId>hocon-fmt-maven-plugin</artifactId>
  <version>0.1.0</version>
  <executions>
    <execution>
      <goals><goal>check</goal></goals> <!-- binds to verify -->
    </execution>
  </executions>
</plugin>
```

`mvn hocon-fmt:format` rewrites. Parameters, relative to the project directory:

| parameter | default |
|---|---|
| `includes` | `src/**/*.conf`, `src/**/*.hocon` |
| `excludes` | none |
| `skip` (`-Dhocon-fmt.skip`) | `false` |

The plugin depends on `eu.ww86:hocon-fmt-java-api`, and the core comes with it; the two are
released in lockstep with the plugin, so a build has nothing else to declare.

## ZIO library

v0.1.0 does not publish this module. Once a release does, add
`"eu.ww86" %% "hocon-fmt-zio" % "<version>"` on the JVM, or use `%%%` in a
Scala.js / Scala Native build. From a checkout, run
`sbt coreJVM/publishLocal zioJVM/publishLocal` and use `0.1.1-SNAPSHOT`, adding the
`coreJS`/`zioJS` or `coreNative`/`zioNative` pair for those platforms: the adapter
depends on `hocon-fmt-core`, so publishing it alone resolves nothing.
The adapter uses ZIO 2.1.26 and has no cats or cats-effect dependency.

```scala
import java.nio.file.Paths
import zio.{IO, UIO}
import eu.ww86.hoconfmt.{Refusal, Verdict}
import eu.ww86.hoconfmt.interop.zio.{FileError, ZioFiles, ZioFormatter}

val formatted: IO[Refusal, String] = ZioFormatter.format("app.port=8080")
val decision: UIO[Verdict] = ZioFormatter.verdict("app.port=8080")
val path = Paths.get("application.conf")
val rewrite: IO[FileError, Verdict] = ZioFiles.format(path)
val report = ZioFiles.check(List(path, Paths.get("local.conf"))).runCollect
```

`ZioFiles.verdict(path)` checks without writing. It and `format(path)` put content
refusals in `FileError.Refused(reason)` and filesystem errors in `FileError.Io(cause)`,
wrapping a JDK call that fails unchecked (a path on a closed ZIP filesystem, say) in an
`IOException` that keeps the original as its cause. `format` returns the original decision:
`NeedsFormatting` means the write completed; `AlreadyFormatted` leaves the file untouched.
`check` is a lazy `ZStream` of `FileOutcome(path, Either[FileError, Verdict])`: it retains
failures as per-file outcomes and continues to the next path. The application decides how
to report them.

Files are read strictly as UTF-8 through blocking `java.nio` operations. Only a
`NeedsFormatting` verdict writes: the adapter stages complete output beside the original, then
atomically replaces the original only when the staged copy can be given the original's owner,
group and every mode bit, setgid included, and when both the file and its directory can be
written; otherwise the formatted text is written in place, which keeps the file but loses the
crash-atomicity of the rename. A failed or cancelled staged write leaves the original intact
and removes the temporary file; filesystems without atomic replacement produce an I/O error.
Symbolic links are followed and retained. A replacement is a new file, so other hard links keep
the old content; an in-place write keeps them too. Avoid concurrent edits to the same file
while formatting.

JVM and Scala Native provide both APIs. Scala.js provides `ZioFormatter` for text only;
`java.nio` file operations belong to the JVM and Native builds.
