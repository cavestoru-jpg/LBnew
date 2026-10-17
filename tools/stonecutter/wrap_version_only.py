"""Wrap a whole Java/Kotlin source file (from its `package` line to the end) in a Stonecutter version block, so it
compiles on the matching nodes only. Line endings are preserved; an already wrapped file is left alone.

Usage: python wrap_version_only.py <condition> <file> [<file> ...]      e.g. ">=26.1"
"""
import sys

cond, *paths = sys.argv[1:]
for path in paths:
    data = open(path, encoding="utf-8", newline="").read()
    nl = "\r\n" if "\r\n" in data else "\n"
    lines = data.split(nl)
    if any(l.startswith("//? if ") for l in lines):
        print("already wrapped", path)
        continue
    i = next(i for i, l in enumerate(lines) if l.startswith("package "))
    while lines and lines[-1] == "":
        lines.pop()
    note = "// This whole file exists on Minecraft " + cond + " only (see AGENTS.md, \"Two Minecraft versions\")."
    lines[i:i] = [note, "//? if " + cond + " {"]
    lines.append("//?}")
    open(path, "w", encoding="utf-8", newline="").write(nl.join(lines) + nl)
    print("wrapped", path)
