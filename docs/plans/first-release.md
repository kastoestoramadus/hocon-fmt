# First release: blockers

Written 2026-10-09 from `main` at `b4a441f`. **v0.1.0 has been on Maven Central since
2026-12-28**; what is still unticked here belongs to later channels. The runbook and the
one-time account setup are in [releasing](../releasing.md); this file only says what stands between
`main` and a tag, in the order to do it. Tick a box in the pull request that closes it.

## Release scope (owner decisions, 2026-10-13 and 2026-12-27)

The first release, v0.1.0, is the JVM core and the sbt 1.x and Maven plugins. The Gradle plugin,
in the scope until 2026-12-27, follows at the same version, so its Portal account does not hold
the release. Native binaries, npm, PyPI, Mill and sbt 2 plugins follow later. The current refusal list ships as it
is: files the formatter cannot prove safe are refused, without writing or breaking a file.
The list has not been reviewed by hand yet; the second release tightens it. The dated JVM
measurement and corpus caveat are in [limitations](../limitations.md#refusals-in-v010).

The workflow no longer implements the earlier split below: since #129 (2026-10-14) it offers the
selective targets [releasing](../releasing.md) describes — a checkbox per target and
`RELEASE_TARGETS` on tags, with `core`, `sbt-plugin` and `maven-plugin` selected
by default, and the Maven and Gradle uploads wired in. What is still missing is the PyPI
publisher job and the npm trusted-publisher job. The superseded plan below is kept only as the
record of that decision.

## Earlier two-wave plan (2026-10-09; scope superseded above)

**Wave 1, the first publish:** the JVM artifacts sbt uploads to Maven Central with `publishRelease`:
`hocon-fmt-core_3`, `hocon-fmt-cats_3`, `hocon-fmt-cli_3`, `eu.ww86:hocon-fmt-java-api` and the sbt
plugin. The adapter is in the list because `hocon-fmt-cli_3`'s POM names it: a repository holding
the other four fails the CLI with `Error downloading eu.ww86:hocon-fmt-cats_3:0.1.0`. The wave-1 dry
run (#79) found that, made `publishRelease` this set, and made `sbt test` check the set is closed.
**Wave 2:** the Maven, Mill and Gradle plugins, PyPI wheels, npm, native binaries, the web script and
the pre-commit hooks. So for wave 1 the PyPI, npm and Gradle accounts below, and items 1 (PyPI, npm,
Gradle jobs) and the Gradle part of the secrets, can wait; a tag in wave 1 must not run the wave 2
jobs. The hooks pin PyPI and npm versions, so they must not be advertised before wave 2.

## Owner's part (accounts, secrets, decisions)

- [ ] Gradle Plugin Portal: sign in, check the portal verifies `eu.ww86` (else fall back to
  `io.github.kastoestoramadus.hocon-fmt` and rename in `gradle-plugin/`, README, usage); add
  `GRADLE_PUBLISH_KEY` and `GRADLE_PUBLISH_SECRET`.
- [ ] PyPI: account, pending trusted publisher (project `hocon-fmt`, workflow `release.yml`,
  environment `pypi`), the `pypi` environment.
- [ ] npm: account; the first version is published by hand from the release's tarball, then the
  trusted publisher is configured.
- [x] Decide the first version: `0.1.0`.
- [x] Publish v0.1.0 in the Central portal: both deployments, 2026-12-28.
- [ ] After publish: tighten the process (see the end).

## Code

1. **`release.yml` has no PyPI publisher job.** It builds the wheels and the npm tarball, uploads
   the npm package as an artifact, attaches the release assets and stages Central; the Gradle
   submission is wired (`com.gradle.plugin-publish` 2.2.1 in `gradle-plugin/build.gradle.kts`,
   `./gradlew publishPlugins` in the workflow behind the `gradle-plugin` checkbox). Missing:
   `pypa/gh-action-pypi-publish` with `environment: pypi` and `id-token: write`; an npm
   trusted-publisher job (npm >= 11.5.1) — the npm job packs the tarball but does not publish.
2. **Done: the Central uploads** (#28, #29, #31). `sonaUpload` and the Maven `deploy` ran with the
   real secrets on the tag (Actions run 52155700326), and the artifacts are public.
3. **Version in six places** (`build.sbt`, `java-api/build.gradle.kts`, `gradle-plugin/build.gradle.kts`,
   `maven-plugin/pom.xml`, `mill-plugin/build.mill`, and the `additional_dependencies` of all four
   hooks in `.pre-commit-hooks.yaml`); `scripts/check-release-version.sh` guards the tag and
   covers `java-api/build.gradle.kts` with the others. The runbook in [releasing](../releasing.md)
   tells which files each selected target checks; unselected channel versions may trail.
4. **Sconfig and refusals.** Every module uses released sconfig 2.2.0 (`build.sbt`). The owner's 2026-10-13 decision is to ship the
   current refusal list in v0.1.0 and tighten it in the second release. Keep
   [limitations](../limitations.md#refusals-in-v010) explicit about that scope.
5. **Release notes.** `gh release create --generate-notes` is the only text today. Write them from
   the improvement log's "Look at again before a release" column (below) and the user-facing
   changes since #21.
6. **Done: the page's "until it is out" line.** `UseIt.scala` says every channel runs from a checkout
   (improvement-log entry #69). Remove the sentence in the release PR, with the coordinates in the
   usage lines pointing at the real version.
7. **Done: `docs/releasing.md` and `ideas.md`** said "nothing has been released yet" in several places;
   update after the first release, along with the `rev:` example.

## Review of the improvement log

`scripts/improvement-log.py` lists the "look at again before a release" items. Those that bite a
release (the rest are post-release or upstream-dependent):

| entry | what to check |
|---|---|
| #72, #68, #63, #44, #43 | file-identity writes: the unix view and the in-place fallback on the release platforms (Linux x86_64/aarch64, macOS arm64) |
| #62, #59, #56, #53 | `eu.ww86:hocon-fmt-java-api` is published with the core; the plugins' worker classpaths resolve it from Central, not from Maven Local |
| #31, #29, #28 | the Central job end to end (item 2) |
| #27 | the Gradle portal accepts `eu.ww86.hocon-fmt` |
| #25 | decide the supported platform contract (no Windows, no terminal stdin) and say it in usage |
| #18, #11 | recheck `docs/releasing.md` against the first real release |
| #16 | does the standalone `web` script still have users, or is it dropped from the release assets |
| #48, #38, #35, #13 | refusal expectations to drop if a newer sconfig ships first |
| #57 | Pages deployment, custom domain and DNS (done: the page is up) |
| #64 | add `changes` to the ruleset's required checks |

## The site's Scala showcase

`ScalaShowcase.published` names the tabs whose coordinates are on Maven Central: core, cats and the
Java API since 0.1.0. Add `zio` and `scalajs` when a release carries them, and exercise the URL
hand-off with edited code on each tab added.
The Java example remains a copyable Java source: Scastie runs Scala, not Java sources.

The page controls the submitted Scala version and dependencies; Scastie's build-settings editor
can change them afterwards. Directive rejection is a UI constraint, not a security boundary.
Enforcing a classpath for arbitrary remote programs requires our own controlled execution service.

Local browser compilation must wait for the browser-scala-probe report. If it proves the core
classpath works in Chrome, stage compiler assets through `site/build`, lazy-load them when the
editor opens, and detect `WebAssembly.JSTag`, `Suspending` and `promising` before loading.
Keep binaries out of Git and retain the Scastie fallback with an explanation when unavailable.

## After the release

- Process: remove the ruleset's admin bypass (`Protect main`, id 24052551, `bypass_actors: []`).
  The owner changes the ruleset.
- Distribution from [ideas](../ideas.md): Homebrew, coursier, Docker, GitHub Action.
- Native CLI: one segfault (exit -11) on a run over 99 files, 20 repeats clean. Watch.
