#!/usr/bin/env python3
"""List the Modrinth entries in the Minecraft catalogs that have a newer version.

For each maven.modrinth library, asks Modrinth for the project's versions on the catalog's
Minecraft version and compares the newest one for the same loader with the pinned version. The
loader comes from the entry name (c2me-fabric) or, failing that, from the pinned version, which
may be a version number or a Modrinth version id. Read-only.
Run it from the repository root.
"""

import json
import sys
import tomllib
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

LOADERS = ("fabric", "neoforge", "forge")
API = "https://api.modrinth.com/v2"
USER_AGENT = "iamkaf/multiloader-conventions (catalogs-outdated)"

listings: dict[tuple[str, str], list[dict]] = {}


def versions_of(project: str, minecraft: str) -> list[dict]:
    """The project's versions for one Minecraft version, newest first."""
    key = (project, minecraft)
    if key not in listings:
        query = urllib.parse.urlencode({"game_versions": json.dumps([minecraft])})
        request = urllib.request.Request(
            f"{API}/project/{urllib.parse.quote(project)}/version?{query}",
            headers={"User-Agent": USER_AGENT},
        )
        with urllib.request.urlopen(request, timeout=30) as response:
            listed = json.load(response)
        listings[key] = sorted(listed, key=lambda v: v["date_published"], reverse=True)
    return listings[key]


def main() -> int:
    behind = 0
    for catalog in sorted(Path("catalogs").glob("mc-*/gradle/libs.versions.toml")):
        data = tomllib.loads(catalog.read_text())
        name = catalog.parts[1]
        minecraft = data["versions"]["minecraft"]
        for alias, library in data.get("libraries", {}).items():
            if not isinstance(library, dict) or library.get("group") != "maven.modrinth":
                continue
            version = library.get("version")
            pinned = data["versions"].get(version["ref"]) if isinstance(version, dict) else version
            if pinned in (None, "null"):
                continue
            project = library["name"]
            try:
                listed = versions_of(project, minecraft)
            except (urllib.error.URLError, TimeoutError) as error:
                print(f"{name} {alias}: Modrinth lookup failed ({error})", file=sys.stderr)
                continue
            loader = next((l for l in LOADERS if alias.endswith(f"-{l}")), None)
            # A catalog pins either the version number or Modrinth's version id.
            current = next((v for v in listed if pinned in (v["id"], v["version_number"])), None)
            loaders = {loader} if loader else set(current["loaders"]) if current else set()
            newest = next((v for v in listed if not loaders or loaders & set(v["loaders"])), None)
            shown = current["version_number"] if current else pinned
            if newest is None or newest["version_number"] == shown:
                continue
            channel = "" if newest["version_type"] == "release" else f" ({newest['version_type']})"
            note = "" if current else f" (Modrinth lists no {pinned} for {minecraft})"
            print(f"{name} {alias}: {shown} -> {newest['version_number']}{channel}{note}")
            behind += 1
    print(f"{behind} entries behind.", file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
