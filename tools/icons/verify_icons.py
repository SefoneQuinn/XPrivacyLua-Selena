#!/usr/bin/env python3
"""
verify_icons.py — sanity-check the centralized icon slots.

    python3 tools/icons/verify_icons.py

Checks that every ic_xpl_* vector exists, is valid, uses the 24dp grid, has at
least one path, and that every theme attribute in values/styles.xml that we own
(expander / appPersistent / settingMenu) points at a drawable that exists.

Exit code 0 = all good, 1 = problems found.
"""

import glob
import os
import re
import sys
import xml.etree.ElementTree as ET

A = "{http://schemas.android.com/apk/res/android}"

SLOTS = [
    "ic_xpl_expander_black", "ic_xpl_expander_white",
    "ic_xpl_chevron_down_black", "ic_xpl_chevron_down_white",
    "ic_xpl_chevron_up_black", "ic_xpl_chevron_up_white",
    "ic_xpl_persistent_black", "ic_xpl_persistent_white",
    "ic_xpl_settings_black", "ic_xpl_settings_white",
]
ATTRS = ["expander", "appPersistent", "settingMenu"]

problems = []


def find_res_dir():
    for c in ("app/src/main/res", "../app/src/main/res", "res"):
        if os.path.isdir(c):
            return c
    sys.exit("Run this from the project root (could not find app/src/main/res)")


def check_vector(path):
    try:
        root = ET.parse(path).getroot()
    except ET.ParseError as e:
        problems.append(f"{path}: not well-formed XML ({e})")
        return
    tag = root.tag
    if tag == "vector":
        vw = root.get(A + "viewportWidth")
        vh = root.get(A + "viewportHeight")
        if vw != "24" or vh != "24":
            problems.append(f"{path}: viewport is {vw}x{vh}, expected 24x24")
        paths = root.findall("path")
        if not paths:
            problems.append(f"{path}: no <path> elements")
        for p in paths:
            if not p.get(A + "pathData"):
                problems.append(f"{path}: a <path> has empty pathData")
    elif tag == "level-list":
        items = root.findall("item")
        if len(items) < 2:
            problems.append(f"{path}: level-list should have >= 2 items")
        for it in items:
            ref = it.get(A + "drawable") or ""
            m = re.match(r"@drawable/(\w+)", ref)
            if m and not os.path.isfile(os.path.join(os.path.dirname(path), m.group(1) + ".xml")):
                problems.append(f"{path}: references missing @drawable/{m.group(1)}")
    else:
        problems.append(f"{path}: unexpected root <{tag}>")


def main():
    res = find_res_dir()
    drawables = os.path.join(res, "drawable")

    print("Icon slots")
    for name in SLOTS:
        path = os.path.join(drawables, name + ".xml")
        if os.path.isfile(path):
            check_vector(path)
            print(f"  OK       {name}.xml")
        else:
            problems.append(f"missing {path}")
            print(f"  MISSING  {name}.xml")

    print("\nTheme attribute mapping (values/styles.xml)")
    styles = os.path.join(res, "values", "styles.xml")
    if os.path.isfile(styles):
        txt = open(styles).read()
        for attr in ATTRS:
            for m in re.finditer(r'<item name="%s">@drawable/(\w+)</item>' % attr, txt):
                ref = m.group(1)
                found = False
                for pattern in ("drawable/%s.xml", "drawable/%s.png"):
                    if os.path.isfile(os.path.join(res, pattern % ref)):
                        found = True
                status = "OK      " if found else "MISSING "
                if not found:
                    problems.append(f"{attr} -> @drawable/{ref} does not exist")
                print(f"  {status} {attr} -> @drawable/{ref}")
    else:
        problems.append("values/styles.xml not found")

    print("\nIcon assets living outside res/drawable/ (should be none for ic_xpl_*)")
    stray = [p for p in glob.glob(os.path.join(res, "drawable-*", "ic_xpl_*"))]
    if stray:
        for s in stray:
            problems.append(f"{s} should live in res/drawable/ (density-independent)")
            print(f"  STRAY    {s}")
    else:
        print("  none — all ic_xpl_* are in res/drawable/ ✔")

    print()
    if problems:
        print(f"{len(problems)} problem(s):")
        for p in problems:
            print("  - " + p)
        sys.exit(1)
    print("All icon slots valid ✔")


if __name__ == "__main__":
    main()
