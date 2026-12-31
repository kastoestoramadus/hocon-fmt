#!/usr/bin/env python3
"""Server-side PR convention check (task 1717, prepared; the owner installs it per repo).

Reads the JSON of `gh pr view <n> --json body,commits,number,isDraft,headRepository,author`
from argv[1] and the conventions file from argv[2] (same file bin/gh-write and the git hooks
read). Refuses, exit 1 with one line per problem: a missing or malformed PR footer block, a
forbidden line in the body (bare Claude Code / robot footers) and a Co-Authored-By trailer
(in the body or a commit) naming nobody on the `human_coauthors` allowlist. The footer block
is what bin/gh-write builds: a `Generated with {pairs}` line (pairs joined by ` and `), with
only the conventions' efforts, optionally followed by `Reviewed by` / `Revised by` lines.
The older `Generated with {model}/{effort} through {assistant}` form is accepted for ever.
Missing **TLDR:** and a commit without an attribution line are printed as notes,
not refusals, because the owner's own commits and small PRs carry none. `gh pr view --json
commits` names no parents (measured 2026-11-15), so no commit is exempt for a `Merge ` subject:
a real merge commit only earns the attribution note, never a refusal.

Task 3171 adds the preview-link rule: the body of a PR must name the preview link of that
PR, `https://<site host>/preview/pr-<its own number>/`. The site host is an argument
(`--site-host`, or the environment `PR_SITE_HOST`); without one the rule stays off, so a repo
that does not wire it keeps the old behaviour. The event action is `--event` (or `PR_EVENT`):
the open-time state of a non-draft PR is legal (the body has no link yet, and an empty body at
open time is legal), every other event demands the link, a draft is judged when it becomes
ready for review, and a fork or a Dependabot PR gets no preview build and is skipped with one
printed reason. A body whose links name only other PRs' numbers is refused on every event.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
from pathlib import Path
from typing import Any

COAUTHOR_TRAILER = re.compile(r"\s*co-authored-by:[ \t]*(.+?)\s*", re.I)
MODEL_ID = r"[A-Za-z0-9][A-Za-z0-9._-]*"
OLD_MODEL_ID = r"[^/\s()]+"  # published footers of the older form named ids such as `qwen3:32b`
def script_footer_patterns(data: Any) -> list[re.Pattern[str]]:
    """The script footers of the names in the conventions' pr_scripts (none without the key)."""
    return [re.compile(rf"Pushed by: script {re.escape(str(name))} \(no model\)")
            for name in data.get("pr_scripts", [])]
SITE_ENV = "PR_SITE_HOST"
EVENT_ENV = "PR_EVENT"


def load_conventions(path: Path) -> Any:
    return json.loads(path.read_text(encoding="utf-8"))  # the maintained JSON file is the boundary


def pair_pattern(data: Any, model_id: str = MODEL_ID) -> str:
    return model_id + r"/(?:" + "|".join(map(re.escape, data["efforts"])) + ")"

def pairs_pattern(data: Any) -> str:
    pair = pair_pattern(data)
    return f"(?:{pair}(?: and {pair})*)"

def template_pattern(data: Any, template: str) -> re.Pattern[str]:
    """A footer template as a whole-line pattern: any model id, only the conventions'
    efforts and assistant names - the same lists bin/gh-write reads (review finding 11).
    `{pairs}` is the compact and-joined list; the legacy marks build their old pattern."""
    marks = {"model": "QQMODELQQ", "effort": "QQEFFORTQQ", "assistant": "QQASSISTANTQQ",
             "pairs": "QQPAIRSQQ"}
    pattern = re.escape(template.format(**marks))
    pattern = pattern.replace(marks["pairs"], pairs_pattern(data))
    pattern = pattern.replace(marks["model"], MODEL_ID)
    pattern = pattern.replace(marks["effort"], "(?:" + "|".join(map(re.escape, data["efforts"])) + ")")
    return re.compile(pattern.replace(marks["assistant"],
                                      "(?:" + "|".join(map(re.escape, data["assistants"].values())) + ")"))

def old_generated_pattern(data: Any) -> re.Pattern[str]:
    """The older `Generated with <model>/<effort> through <assistant>` line, read for ever."""
    assistants = "|".join(map(re.escape, data["assistants"].values()))
    return re.compile(rf"Generated with {pair_pattern(data, OLD_MODEL_ID)} through (?:{assistants})")

def old_pass_pattern(data: Any) -> re.Pattern[str]:
    """One older `Reviewed by` / `Revised by` line."""
    assistants = "|".join(map(re.escape, data["assistants"].values()))
    return re.compile(rf"(?:Reviewed|Revised) by {pair_pattern(data, OLD_MODEL_ID)}(?: through (?:{assistants}))?")

def new_generated_pattern(data: Any) -> re.Pattern[str]:
    return re.compile(rf"Generated with {pairs_pattern(data)}")


def unallowed_trailer(data: Any, text: str) -> str | None:
    """The first whole Co-Authored-By line of the text naming nobody on the human allowlist."""
    humans = [str(h).lower() for h in data.get("human_coauthors", [])]
    for line in text.splitlines():
        m = COAUTHOR_TRAILER.fullmatch(line)
        if m is not None and not any(h in m.group(1).lower() for h in humans):
            return line.strip()
    return None


def preview_link_pattern(host: str) -> re.Pattern[str]:
    """Every preview link of that site, with the PR number it names."""
    return re.compile(r"https://" + re.escape(host) + r"/preview/pr-(\d+)/")


def preview_verdicts(pr: dict[str, Any], site_host: str, event: str) -> list[str]:
    """The body must name the preview link of this PR: https://<site>/preview/pr-<its number>/.

    A fork or a Dependabot PR gets no preview build and is skipped with one printed reason.
    A draft is judged when it becomes ready for review. The open-time state of a non-draft PR
    is legal: the body names no link yet. A link that names another PR's number is refused on
    every event."""
    number = pr.get("number")
    if not isinstance(number, int) or isinstance(number, bool):
        return ["refused: the PR number is missing from the PR view data, so the preview link "
                "cannot be checked (the workflow must ask gh for `number`)"]
    author = pr.get("author")
    login = str(author.get("login", "")) if isinstance(author, dict) else ""
    if bool(pr.get("isCrossRepository")):
        return ["note: skipped: the PR comes from a fork; no preview is built for a fork PR"]
    if login.lower().startswith("dependabot"):
        return ["note: skipped: the PR is opened by Dependabot; no preview is built for it"]
    if bool(pr.get("isDraft")):
        return ["note: the PR is a draft; the preview link is required from ready-for-review on"]
    body = str(pr.get("body", ""))
    own = f"https://{site_host}/preview/pr-{number}/"
    named = {int(found) for found in preview_link_pattern(site_host).findall(body)}
    if number in named:
        return []
    if named:
        others = ", ".join(f"#{other}" for other in sorted(named))
        return [f"refused: the PR body names the preview link of PR {others}, not its own {own}; "
                "the link must name this PR's number"]
    if event == "opened":
        return [f"note: the body names no preview link yet; {own} is required from the first edit on"]
    return [f"refused: the PR body must name its own preview link {own}"]


def problems(pr: dict[str, Any], conventions_path: Path, site_host: str | None = None,
             event: str | None = None) -> list[str]:
    """The verdicts of the gate: `refused:` lines fail the check, `note:` lines do not."""
    data = load_conventions(conventions_path)
    script_footers = script_footer_patterns(data)
    generated = [template_pattern(data, str(data["pr_footer_template"])),
                 new_generated_pattern(data), old_generated_pattern(data), *script_footers]
    reviewed = [template_pattern(data, str(data["reviewed_by_template"])),
                re.compile(rf"Reviewed by {pairs_pattern(data)}")]
    revised = [template_pattern(data, str(data["revised_by_template"])),
               re.compile(rf"Revised by {pairs_pattern(data)}")]
    forbidden_lines = [re.compile(p, re.I) for p in data["forbidden"]["lines"]]
    forbidden_trailers = [re.compile(p, re.I) for p in data["forbidden"]["trailers"]]
    verdicts: list[str] = []
    host = (site_host.strip() or None) if site_host is not None else (os.environ.get(SITE_ENV, "").strip() or None)
    act = event if event is not None else (os.environ.get(EVENT_ENV, "").strip() or "edited")
    body = str(pr.get("body", ""))
    is_draft = bool(pr.get("isDraft"))
    body_lines = [line.strip() for line in body.splitlines() if line.strip()]
    # the open-time state of a non-draft PR is legal: the body may be empty and carries no
    # footer and no preview link yet; every other event judges the body
    opened_empty = act == "opened" and not body.strip() and not is_draft
    if not opened_empty:
        block = list(body_lines)  # the footer block gh-write builds may end in Reviewed/Revised lines
        passes = [*reviewed, *revised, old_pass_pattern(data)]
        while block and any(p.fullmatch(block[-1]) for p in passes):
            block.pop()
        if not block or not any(g.fullmatch(block[-1]) for g in generated):
            verdicts.append(
                f"refused: the PR body footer is missing or malformed; the body must end with "
                f"`{str(data['pr_footer_template']).replace('{pairs}', '<model-id>/<effort>')}` "
                f"(bin/gh-write appends it; `gh pr edit` alone does not)"
            )
        for pattern in forbidden_lines:
            for line in body_lines:
                if pattern.search(line):
                    verdicts.append(f"refused: forbidden footer line in body: {line.strip()!r} ({pattern.pattern})")
        for pattern in forbidden_trailers:
            if pattern.search(body):
                verdicts.append(f"refused: AI Co-Authored-By trailer in the PR body ({pattern.pattern})")
        trailer = unallowed_trailer(data, body)
        if trailer is not None:
            verdicts.append(f"refused: a Co-Authored-By trailer not on the human allowlist in the PR body: {trailer!r}")
        if not any(line.startswith(str(data["tldr_prefix"])) for line in body_lines):
            verdicts.append("note: the body does not open with **TLDR:** (owner rule for PR bodies)")
        if host is not None:
            verdicts.extend(preview_verdicts(pr, host, act))
    for commit in pr.get("commits", []):
        oid = str(commit.get("oid", "?"))[:8]
        message = f"{commit.get('messageHeadline', '')}\n{commit.get('messageBody', '')}"
        commit_trailer = unallowed_trailer(data, message)
        if commit_trailer is not None or any(pattern.search(message) for pattern in forbidden_trailers):
            verdicts.append(f"refused: commit {oid} carries an AI Co-Authored-By trailer "
                            f"({commit_trailer or 'pattern match'})")
        template = str(data.get("commit_ai_template", "AI: {pairs}"))
        key = template.partition("{pairs}")[0].split(":", 1)[0].strip().lower() or "ai"
        hint = template.replace("{pairs}", "<model-id>/<effort>")
        pair = rf"{MODEL_ID}/(?:{'|'.join(map(re.escape, [*data['efforts'], 'unknown', 'unknown-effort']))})"
        has_ai = any(re.fullmatch(rf"{re.escape(key)}[ \t]*:[ \t]*{pair}(?:,{pair})*[ \t]*", line, re.I) is not None
                     or any(pattern.fullmatch(line) is not None for pattern in script_footers)
                     for line in message.splitlines())
        if "Helped by:" not in message and "AI assistance:" not in message and not has_ai:
            verdicts.append(f"note: commit {oid} has no `{hint}` trailer (owner convention)")
    return verdicts


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(
        description="Check a PR body and its commits against the attribution convention.")
    parser.add_argument("pr_view", help="the JSON of `gh pr view <n> --json ...`")
    parser.add_argument("conventions", nargs="?",
                        help="the conventions file (default: github.json next to this script)")
    parser.add_argument("--site-host", default=None,
                        help="the site host the preview link must name (default: $" + "{SITE_ENV})")
    parser.add_argument("--event", default=None,
                        help="the pull_request event action (default: $" + "{EVENT_ENV}, else edited)")
    args = parser.parse_args(argv[1:])
    conventions = Path(str(args.conventions)) if args.conventions else Path(__file__).parent / "github.json"
    pr: dict[str, Any] = json.loads(Path(str(args.pr_view)).read_text(encoding="utf-8"))  # gh's JSON is the boundary
    site_host = str(args.site_host) if args.site_host is not None else None
    event = str(args.event) if args.event is not None else None
    verdicts = problems(pr, conventions, site_host, event)
    for verdict in verdicts:
        print(verdict)
    return 1 if any(v.startswith("refused") for v in verdicts) else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
