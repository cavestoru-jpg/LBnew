"""Turn one exact block of a source file into a Stonecutter version branch, in the canonical form Stonecutter itself
writes. src/ is always the 26.1 form, so 1.21.11 code is written commented out:

  replace (default):  python sc_if.py <file> <old_block_file> <legacy_block_file>
      <indent>//? if >=26.1 {
      <old block, unchanged>
      <indent>//?} else {
      <indent>/*<first 1.21.11 line>
      <more 1.21.11 lines>
      <indent>*///?}

  modern only:        python sc_if.py <file> <old_block_file> --modern-only
      the old block is kept for 26.1 and dropped on 1.21.11:
      <indent>//? if >=26.1 {
      <old block>
      <indent>//?}

  legacy add:         python sc_if.py <file> <anchor_block_file> <legacy_block_file> --legacy-add
      the anchor block stays as it is (both versions) and 1.21.11-only lines are inserted right after it:
      <anchor block>
      <indent>//? if <26.1 {
      <indent>/*<first 1.21.11 line>
      <more 1.21.11 lines>
      <indent>*///?}

The old/anchor block must match exactly once. In a .java file a comment opener or closer inside the 1.21.11 lines is
escaped (`/*` -> `/^*`, `*/` -> `^/`), as Stonecutter does, because Java comments do not nest; Kotlin comments nest
and are left alone. Block files may have any line endings; the edited file keeps its own. Marker indentation is
taken from the first non-empty line of the old/anchor block.
"""
import sys


def read_block(path):
    text = open(path, encoding="utf-8").read().replace("\r\n", "\n")
    return text[:-1] if text.endswith("\n") else text


def commented(lines, indent, close):
    head = lines[0]
    head_indent = head[: len(head) - len(head.lstrip())]
    return [head_indent + "/*" + head.lstrip()] + lines[1:] + [indent + "*/" + close]


def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    flags = {a for a in sys.argv[1:] if a.startswith("--")}
    unknown = flags - {"--modern-only", "--legacy-add"}
    if unknown:
        sys.exit(f"unknown flag(s): {unknown}")
    path, old_path = args[0], args[1]

    data = open(path, encoding="utf-8", newline="").read()
    nl = "\r\n" if "\r\n" in data else "\n"
    text = data.replace("\r\n", "\n")

    old = read_block(old_path)
    count = text.count(old)
    if count != 1:
        sys.exit(f"{path}: the old block matches {count} times, it must match exactly once")

    first = next(l for l in old.split("\n") if l.strip())
    indent = first[: len(first) - len(first.lstrip())]

    legacy_lines = []
    if "--modern-only" not in flags:
        legacy = read_block(args[2])
        if path.endswith(".java"):
            legacy = legacy.replace("/*", "/^*").replace("*/", "^/")
        legacy_lines = legacy.split("\n")

    if "--modern-only" in flags:
        out = [indent + "//? if >=26.1 {", old, indent + "//?}"]
    elif "--legacy-add" in flags:
        out = [old, indent + "//? if <26.1 {"] + commented(legacy_lines, indent, "//?}")
    else:
        out = [indent + "//? if >=26.1 {", old, indent + "//?} else {"] + commented(legacy_lines, indent, "//?}")

    text = text.replace(old, "\n".join(out), 1)
    open(path, "w", encoding="utf-8", newline="").write(text.replace("\n", nl))
    print("ok", path)


main()
