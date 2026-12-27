#!/usr/bin/env python3
"""Reads a uiautomator dump: list what is on screen, or find the centre of a node by its text or description.

  ui.py list dump.xml            every node that has a text or a description, with its bounds and whether it is clickable
  ui.py find dump.xml NEEDLE     "x y" of the first node whose text or description contains NEEDLE (an exact match first, then clickable ones)
  ui.py has  dump.xml NEEDLE     exit code 0 when some node contains NEEDLE
"""
import re
import sys
import xml.etree.ElementTree as ET


def nodes(path):
    for n in ET.parse(path).getroot().iter("node"):
        b = re.findall(r"\d+", n.get("bounds", ""))
        if len(b) != 4:
            continue
        x1, y1, x2, y2 = map(int, b)
        yield {
            "text": n.get("text", ""), "desc": n.get("content-desc", ""), "cls": n.get("class", "").split(".")[-1],
            "click": n.get("clickable") == "true", "box": (x1, y1, x2, y2), "centre": ((x1 + x2) // 2, (y1 + y2) // 2),
        }


def main():
    cmd, path = sys.argv[1], sys.argv[2]
    needle = sys.argv[3] if len(sys.argv) > 3 else ""
    items = list(nodes(path))
    if cmd == "list":
        for n in items:
            if n["text"] or n["desc"]:
                x1, y1, x2, y2 = n["box"]
                print(f'{"*" if n["click"] else " "} [{x1},{y1},{x2},{y2}] {n["cls"]}: {n["text"]} | {n["desc"]}')
        print(f"({len(items)} nodes)")
        return 0
    hits = [n for n in items if needle in n["text"] or needle in n["desc"]]
    hits.sort(key=lambda n: (n["text"] != needle and n["desc"] != needle, not n["click"]))
    if cmd == "has":
        return 0 if hits else 1
    if cmd == "find":
        if not hits:
            return 1
        print("%d %d" % hits[0]["centre"])
        return 0
    return 2


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
