# 2027-01-01 — 175 — The release publishes only after the test suite passes

**Change:** `release.yml` has a `tests` job running `sbt test`, and every publishing job needs it; `scripts/release-workflow-test.py` pins the wiring.

**Look at again before a release:** the sbt, Gradle and Maven plugin suites and `acceptance/test` are outside `sbt test`, so the gate does not cover them.
