#!/usr/bin/env python3
"""Check binary-compatibility-validator .api dumps for member ordering.

BCV emits members sorted lexicographically by member name (modifiers do not
participate), e.g. component1, component10, component2, ..., component9.
A hand edit that places component10 after component9 makes apiCheck fail
even though the API surface is unchanged. This script catches that class of
error without needing Gradle: within each class block, `fun` names must be
in non-decreasing lexicographic order, and class headers must be sorted.

Fields are skipped: BCV places some fields (Companion, INSTANCE, const val)
before <init>, which name order alone would flag falsely.

Usage: python3 tools/check-api-order.py [repo-root]
Exit code 1 with one line per inversion if any dump is out of order.
"""
import glob
import os
import re
import sys

FUN_RE = re.compile(r"\bfun ([^ (]+)")


def check_file(path):
    problems = []
    headers = []
    fun_names = []

    def flush_block():
        for a, b in zip(fun_names, fun_names[1:]):
            if a > b:
                problems.append(f"{path}: fun {a} before {b} (out of order)")
        fun_names.clear()

    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if line.startswith("\t"):
            m = FUN_RE.search(line)
            if m:
                fun_names.append(m.group(1))
        elif line.strip() and line.strip() != "}":
            flush_block()
            m = re.search(r"\bclass ([^ :{]+)", line)
            headers.append(m.group(1) if m else line)
    flush_block()
    for a, b in zip(headers, headers[1:]):
        if a > b:
            problems.append(f"{path}: class header out of order: {a!r} before {b!r}")
    return problems


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else os.getcwd()
    dumps = sorted(glob.glob(os.path.join(root, "*/api/**/*.api"), recursive=True))
    if not dumps:
        print(f"no .api dumps found under {root}", file=sys.stderr)
        return 1
    problems = []
    for dump in dumps:
        problems.extend(check_file(dump))
    for problem in problems:
        print(problem)
    if problems:
        return 1
    print(f"api order OK ({len(dumps)} dumps)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
