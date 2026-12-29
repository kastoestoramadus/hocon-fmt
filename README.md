# hocon-fmt

A formatter for [HOCON](https://github.com/lightbend/config/blob/main/HOCON.md) configuration
files: plugins for sbt, Gradle and Maven and a command line tool, all running one Scala 3 core.
v0.1.0 is on Maven Central. The Gradle plugin follows at the same version. Native binaries, npm and PyPI packages, pre-commit hooks and a Mill plugin follow later; the sbt
plugin is built and tested for sbt 2 as well, and that flavour is published later.

```
$ cat application.conf
app {
    name  =  "svc"
   port =8080
  include "local.conf"
  db { url = "jdbc:postgresql://localhost/app" }
}

$ hocon-fmt application.conf && cat application.conf
Running HOCON formatter for 1 files.
app {
  name = svc
  port = 8080
  include "local.conf"
  db.url = "jdbc:postgresql://localhost/app"
}
```

## What v0.1.0 covers

The first release is the JVM core, the cats-effect adapter, the command line, the Java API and the
sbt 1.x and Maven plugins. The Gradle plugin follows at the same version, once the Plugin Portal has accepted it. The sbt plugin for
sbt 2 is built and tested but published later, together with Native binaries, npm, PyPI and Mill. v0.1.0 ships
with one rule for refusals: a file the formatter cannot parse, or cannot prove safe to write, is
left alone. On 1,257 `.conf` files from 24 public repositories (measured on the JVM, 2026-12-26) it
refused 67 (5.3%): Lightbend's parser rejects 65 of them too, most being configuration of other
programs such as Redis or Mosquitto, and 2 are not UTF-8. The set includes parser test fixtures, so
this is not a production prevalence estimate. Refusal never writes or breaks a file.
See [known limitations](docs/limitations.md#refusals-in-v010).

## It refuses rather than corrupts

The tool writes files, so "produced something" is not good enough. Before handing text back it
checks that the output parses again, that a second pass would not change it, and that no comment
or include went missing; it decodes files strictly as UTF-8. A file that fails any of this is reported and
left byte-for-byte untouched, without failing the run. [Known limitations](docs/limitations.md)
lists the inputs this applies to.

Parsing HOCON resolves `include` directives and keeps nothing to render, so a resolving round
trip deletes them. The formatter runs on sconfig's syntax-preserving document engine, which keeps
each whole statement as written and never loads an include; see
[architecture](docs/architecture.md#include-statements).

## Feedback

Have a feature request? Add it as a comment on the [Wishlist](https://github.com/kastoestoramadus/hocon-fmt/issues/22),
one idea per comment with a short use case. React with 👍 to ideas you would use.
For bugs, [open a bug report](https://github.com/kastoestoramadus/hocon-fmt/issues/new/choose)
with the formatter version and a minimal example.

## Use it

| channel | |
|---|---|
| ZIO library | `hocon-fmt-zio`, not in v0.1.0: typed refusals, file formatting and streamed checks; JVM / Native, text on Scala.js |
| command line | `hocon-fmt [--check] [--separator =|:] <file>...`: `cs launch eu.ww86:hocon-fmt-cli_3:0.1.0 -- <args>` ([coursier](https://get-coursier.io), Java 17+); native binaries, `pipx` and `npx` packages follow in wave 2 |
| pre-commit | hooks `hocon-fmt` and `hocon-fmt-check` from this repository, running the native binary. The hooks ship in wave 2: they pin PyPI and npm versions published only then |
| sbt | `addSbtPlugin("eu.ww86" % "sbt-hocon-fmt" % "0.1.0")`, then `hoconFormat` / `hoconFormatCheck`; the sbt 2 flavour (`_sbt2_3`, same coordinates) is built and tested, published later |
| Gradle | `id("eu.ww86.hocon-fmt")`, then `hoconFormat` / `hoconFormatCheck` (part of `check`); not on the Plugin Portal yet |
| Maven | `hocon-fmt-maven-plugin`, goals `format` / `check` (bound to `verify`) |
| Mill | second wave: tested on Mill 1.1.4 and 1.1.10 through an isolated Java API loader. `eu.ww86::mill-hocon-fmt`, trait `HoconFormatterModule`, then `__.hoconFormat` / `__.hoconFormatCheck` |

Configuration for each: [usage](docs/usage.md). A browser build for web pages is on its way:
see [playground](docs/playground.md).

**Status:** v0.1.0 is on Maven Central: the core, the cats-effect adapter, the command line, the Java API and
the sbt 1.x and Maven plugins. The other channels can be tried from a checkout;
[releasing](docs/releasing.md) lists what publishing them needs.

## Try it from a checkout

For the channels v0.1.0 does not publish, or for a change that is not released yet. A checkout builds
`0.1.1-SNAPSHOT`, so the snippets here name that version.

You need Java 17+, sbt, Node and clang; Python and pre-commit for the hooks. One command builds
the command line tools and puts the core, the Java API and the sbt plugin where local builds find them:

```bash
sbt cliNative/nativeLink cliJS/npmPackage web/bundle coreJVM/publishLocal javaApi/publishLocal coreJVM/publishM2 javaApi/publishM2 sbtPlugin/publishLocal
```

Scala Native's linker prints warnings about `.note.GNU-stack` marked `[error]`; the build still
succeeds.

Each channel below does the same three things to a file, such as the `application.conf` above:
**check** names it and fails, **format** rewrites it, and a `.conf` that is not HOCON (try an
nginx config) is reported and left byte for byte as it was. Worth trying on top: a file with
includes and comments, a file that is not UTF-8, and formatting twice.

**Command line**, in three builds of the same program:

```bash
cli/.native/target/scala-3.9.0/hocon-fmt --check application.conf   # exit 1: not formatted
node cli/.js/target/npm-package/hocon-fmt.js application.conf        # rewrites it
sbt "cliJVM/run --check application.conf"                                  # paths from where sbt runs
```

**pre-commit**, in a git repository of your own, with a wheel built from the native binary:

```bash
python3 python/build_wheel.py --binary cli/.native/target/scala-3.9.0/hocon-fmt --out dist
```

```yaml
# .pre-commit-config.yaml
repos:
  - repo: /path/to/hocon-fmt          # this checkout
    rev: <commit>                     # git rev-parse HEAD in it: pre-commit installs a commit
    hooks:
      - id: hocon-fmt
        additional_dependencies: [/path/to/hocon-fmt/dist/<the wheel build_wheel.py printed>]
```

After `pre-commit install`, committing an unformatted `.conf` stops with the file formatted;
staging it again lets the commit through. `scripts/pre-commit-e2e.sh` runs all four hooks, native
and Node, the same way in a throwaway repository.

**sbt**: in a project with `src/main/resources/application.conf`, then `sbt hoconFormatCheck` and
`sbt hoconFormat`.

```scala
// project/plugins.sbt
addSbtPlugin("eu.ww86" % "sbt-hocon-fmt" % "0.1.1-SNAPSHOT")
```

**Gradle**: `(cd gradle-plugin && ./gradlew publishToMavenLocal)`, then in a project with
`src/main/resources/application.conf`, `gradle hoconFormatCheck` and `gradle hoconFormat`. Without
a Gradle of your own, this checkout's wrapper works from the project:
`/path/to/hocon-fmt/gradle-plugin/gradlew hoconFormatCheck`.

```kotlin
// settings.gradle.kts
pluginManagement { repositories { mavenLocal(); gradlePluginPortal() } }

// build.gradle.kts
plugins { id("eu.ww86.hocon-fmt") version "0.1.1-SNAPSHOT" }
repositories { mavenLocal(); mavenCentral() }
```

**Maven**: `(cd maven-plugin && ./mvnw install -Dinvoker.skip)`, then add the plugin to a
project's `<build><plugins>`, and run `mvn hocon-fmt:check` and `mvn hocon-fmt:format`,
or `/path/to/hocon-fmt/maven-plugin/mvnw` in place of `mvn`.

```xml
<plugin>
  <groupId>eu.ww86</groupId>
  <artifactId>hocon-fmt-maven-plugin</artifactId>
  <version>0.1.1-SNAPSHOT</version>
</plugin>
```

**Mill**: `sbt coreJVM/publishLocal javaApi/publishLocal`, then
`(cd mill-plugin && ./mill publishLocal)`. Copy the launcher `mill-plugin/mill` into
a build with `app/resources/application.conf`, and run `./mill __.hoconFormatCheck` and
`./mill __.hoconFormat`.

```scala
//| mvnDeps:
//| - eu.ww86::mill-hocon-fmt::0.1.1-SNAPSHOT
package build
import mill.*, javalib.*
import eu.ww86.hoconfmt.mill.HoconFormatterModule

object app extends JavaModule, HoconFormatterModule
```

**Web script**, loaded the way a `<script>` tag loads it:

```bash
node -e "require('vm').runInThisContext(require('fs').readFileSync('web/target/bundle/hocon-fmt.js', 'utf8')); console.log(HoconFormatter.format('a   =   1'))"
```

## Build from source

```bash
sbt test                    # core, cats and CLI on JVM, Scala.js and Native, plus web and site
```

The plugins build on their own; [AGENTS.md](AGENTS.md) lists every command. [Tests](docs/testing.md)
describes the suites. Contributors and coding agents: start with [AGENTS.md](AGENTS.md).

Licensed [Apache-2.0](LICENSE) after v0.1.0; v0.1.0 itself is GPL-3.0. Packages that contain sconfig carry its
notice in [NOTICE](NOTICE).
