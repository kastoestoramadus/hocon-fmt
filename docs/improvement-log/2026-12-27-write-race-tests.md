# 2026-12-27 — — — The write-safety races are placed, not timed

**Change:** two CLI tests slept 600 ms to change a file while it was being formatted. Formatting 10,000 keys now ends
in 0.3 to 0.9 s, so main went red once when the edit met the rename. `CmdApi.act` is split from the read, and the tests
change the file between the two. The instant between the last check and the rename is stated in the limitations.

**Look at again before a release:** —
