#!/usr/bin/env python3
"""Fast source-level equivalent of SettingsResourceContractTest."""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[2] / "app/src/main/res"
def keys(directory):
    result = set()
    for path in sorted(directory.glob("*.xml")):
        result.update(node.get("name", "") for node in ET.parse(path).iter("string"))
    return result

defaults = keys(root / "values")
locales = sorted(p for p in root.iterdir()
                 if p.is_dir() and re.fullmatch(r"values-[a-z]{2,3}(?:-r[A-Z]{2})?", p.name))
if not defaults or not locales:
    sys.exit("Default strings or locale directories missing")
failed = False
for locale in locales:
    missing = defaults - keys(locale)
    if missing:
        print(f"{locale.name} is missing: {', '.join(sorted(missing))}", file=sys.stderr)
        failed = True
if failed:
    sys.exit(1)
print(f"Verified {len(defaults)} string keys in {len(locales)} locales.")
