#!/usr/bin/env python3
"""Point the Minecraft catalogs at a library's new release.

Usage: bump-catalogs.py LIBRARY VERSION...

Each VERSION is a published version such as 11.8.0+26.4; the part after "+" names the catalog
(catalogs/mc-26.4). The script rewrites LIBRARY's entry under [versions] in each catalog that has
one, and prints a commit message when anything changed. Run it from the repository root.
"""

import re
import sys
from pathlib import Path

NAMES = {"amber": "Amber", "konfig": "Konfig", "liteminer": "Liteminer", "teakit": "TeaKit"}


def main(library: str, versions: list[str]) -> None:
    if library not in NAMES:
        sys.exit(f"Unknown library {library}; expected one of {', '.join(NAMES)}.")
    entry = re.compile(rf'^{re.escape(library)} = "[^"]*"$', re.MULTILINE)
    updated: list[str] = []
    for version in versions:
        base, plus, minecraft = version.partition("+")
        if not plus:
            sys.exit(f"{version} does not name its Minecraft version after a '+'.")
        catalog = Path("catalogs", f"mc-{minecraft}", "gradle", "libs.versions.toml")
        if not catalog.is_file():
            print(f"Skipped {version}: no catalog for Minecraft {minecraft}.", file=sys.stderr)
            continue
        text = catalog.read_text()
        if entry.search(text) is None:
            print(f"Skipped {version}: mc-{minecraft} has no {library} entry.", file=sys.stderr)
            continue
        rewritten = entry.sub(f'{library} = "{version}"', text, count=1)
        if rewritten != text:
            catalog.write_text(rewritten)
            updated.append(base)
    if updated:
        bases = list(dict.fromkeys(updated))
        print(f"Update {NAMES[library]} to {', '.join(bases)} in the Minecraft catalogs")


if __name__ == "__main__":
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    main(sys.argv[1], sys.argv[2:])
