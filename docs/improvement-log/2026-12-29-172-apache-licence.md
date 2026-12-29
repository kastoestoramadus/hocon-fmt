# 2026-12-29 — #172 — Apache-2.0 instead of GPL-3.0

**Change:** hocon-fmt is licensed under Apache-2.0 from the next version on, so that libraries and
closed programs can embed the core and its adapters; v0.1.0 stays GPL-3.0. The wheel, the npm package
and the web script carry LICENSE and NOTICE, and NOTICE names sconfig, which they contain.

**Look at again before a release:** NOTICE names sconfig only. The binaries, the npm package and the
page also contain other libraries (fs2, sjavatime, Laminar and more); list their notices before wave 2.
