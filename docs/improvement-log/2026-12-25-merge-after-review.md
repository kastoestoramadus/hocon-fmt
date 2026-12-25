# 2026-12-25 — Merge only after a review by another model family

**Change:** AGENTS.md no longer lets a PR in on green CI alone. A reviewer of another model family passes its last
commit first, and what the review finds is fixed in the same PR. This replaces the merge rule of entry 803a770.

**Look at again before a release:** the bullet still starts with "Until the first release"; decide what holds after
it, and remove the ruleset's admin bypass.
