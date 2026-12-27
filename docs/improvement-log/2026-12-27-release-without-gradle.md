# 2026-12-27 — — — The first release leaves the Gradle plugin out

**Change:** v0.1.0 is the JVM core and the sbt 1.x and Maven plugins. The Gradle plugin needs a Plugin Portal account
and a manual review, so it follows at the same version instead of holding the release; the release workflow no longer
selects it by default. The POMs sbt publishes state `early-semver`, so sbt can warn about incompatible versions.

**Look at again before a release:** select `gradle-plugin` by default again once the Portal has accepted it.
