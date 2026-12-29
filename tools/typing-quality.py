"""Compare content-free TypingTasksTest status files from two builds."""
import argparse
import re
from pathlib import Path
from typing import NamedTuple


class Result(NamedTuple):
    id: int
    rank: int
    empty: int
    pages: int
    switches: int
    deletes: int
    direct: int
    complete: int
    actions: int
    length: int


def read(path, split):
    groups = {}
    ids = [i for i in range(1, 101) if (i % 5 == 0) == (split == "check")]
    text = path.read_text(encoding="utf-8-sig")
    if ("FAILURES!!!" in text or "INSTRUMENTATION_STATUS_CODE: -" in text or
            not re.search(r"^OK \([1-9]\d* tests?\)$", text, re.M)):
        raise ValueError("Incomplete instrumentation run")
    for key, data in re.findall(r"^INSTRUMENTATION_STATUS: road_" + split + r"_(\w+)=(.+)$", text, re.M):
        values = [Result(*map(int, row.split(","))) for row in data.split(";")]
        if key in groups or [r.id for r in values] != ids:
            raise ValueError(f"Missing or duplicated tasks in {key}")
        if any(r.actions < 1 or r.length < 1 or r.complete not in (0, 1) or
               r.direct not in (0, 1) or not 0 <= r.rank <= 8 or
               r.empty not in (0, 1) or (r.empty and r.rank) or not 0 <= r.pages <= 4 or
               r.switches not in (0, 2) or r.deletes < 0 or
               r.switches + r.pages + r.deletes >= r.actions for r in values):
            raise ValueError(f"Invalid result in {key}")
        groups[key] = values
    expected = {mode + "_" + group for mode in ("on", "off")
                for group in ("full", "initial", "proper", "typo", "mixed")} | {"off_nine"}
    if set(groups) != expected:
        raise ValueError("Missing or unexpected groups")
    return groups


def rate(rows):
    return "%.2f" % (100 * sum(r.actions for r in rows) / sum(r.length for r in rows)) if rows else "-"


def describe(key, rows):
    ok = [r for r in rows if r.complete]
    print(key, len(rows), sum(r.rank == 1 for r in rows), sum(1 <= r.rank <= 3 for r in rows),
          sum(r.empty for r in rows), sum(r.pages for r in rows), sum(r.switches for r in rows),
          sum(r.deletes for r in rows), sum(r.direct and r.complete for r in rows), len(ok),
          sum(r.actions for r in ok), rate(ok))


def report(groups):
    print("group n first top3 empty pages switches deletes direct complete actions per100")
    for key, rows in groups.items():
        describe(key, rows)
        if key.endswith("typo"):
            for i, name in enumerate(("repeat", "swap", "omit", "adjacent-extra")):
                describe("  " + name, [r for r in rows if (r.id - 1) % 4 == i])
    for name in ("full", "initial", "proper", "mixed", "typo"):
        pairs = list(zip(groups["off_" + name], groups["on_" + name]))
        print(name, "rescued", sum(not (a.direct and a.complete) and b.direct and b.complete for a, b in pairs),
              "lost", sum(a.direct and a.complete and not (b.direct and b.complete) for a, b in pairs),
              "lost-first", sum(a.rank == 1 and b.rank != 1 for a, b in pairs))


def compare(before, after):
    failed = []
    for key, rows in before.items():
        pairs = list(zip(rows, after[key], strict=True))
        if any(a.length != b.length or a.id != b.id for a, b in pairs):
            raise ValueError("Mismatched tasks")
        both = [(a, b) for a, b in pairs if a.complete and b.complete]
        left, right = [a for a, _ in both], [b for _, b in both]
        lost = [a.id for a, b in pairs if a.complete and not b.complete]
        gained = [a.id for a, b in pairs if b.complete and not a.complete]
        lost_first = [a.id for a, b in pairs if a.rank == 1 and b.rank != 1]
        delta = sum(b.actions - a.actions for a, b in both)
        print(key, "paired", len(both), rate(left), "->", rate(right), "lost", lost,
              "gained", gained, "first regressed", lost_first, "action delta", delta)
        if lost or delta > 0 or (key.endswith("full") and lost_first):
            failed.append(key)
        if key == "on_initial" and len(gained) <= len(lost):
            failed.append("no initials gain")
    if failed:
        raise SystemExit("Review regressions before expanding: " + ", ".join(failed))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("split", choices=["dev", "check"])
    parser.add_argument("run", type=Path)
    parser.add_argument("--before", type=Path)
    args = parser.parse_args()
    current = read(args.run, args.split)
    report(current)
    if args.before:
        compare(read(args.before, args.split), current)
