"""Plan CI jobs from version metadata without configuring Minecraft in Gradle."""

import json
import os
from pathlib import Path
import re
import subprocess


LOADERS = ("fabric", "forge", "neoforge")
# Older lines that break differently from the newest one.
CANARY_VERSIONS = ("1.20.1", "1.18.2")
# Any versions/<version>/ directory, so a build planned from a subdirectory also sees overlays of builds beside it.
VERSION_PATH = re.compile(r"(?:^|/)versions/([^/]+)/")


def changed_files(root, event, base_ref="", before_sha=""):
    if event == "pull_request":
        if not base_ref:
            raise ValueError("Missing pull request base branch")
        revision = f"refs/remotes/origin/{base_ref}...HEAD"
    elif event == "push" and before_sha and set(before_sha) != {"0"}:
        if not re.fullmatch(r"[0-9a-f]{40}", before_sha):
            raise ValueError("Invalid previous commit")
        revision = f"{before_sha}..HEAD"
    else:
        return None
    result = subprocess.run(
        ["git", "diff", "--name-only", "--no-renames", "-z", revision, "--"],
        cwd=root, check=True, capture_output=True, text=True,
    )
    return [path for path in result.stdout.split("\0") if path]


def selected_versions(versions, changes, ignore_teakit_tests=False):
    if changes is None:
        return sorted(versions)
    selected = set()
    for path in changes:
        if (
            path.endswith(".md")
            or Path(path).name.startswith("LICENSE")
            or path in (".gitignore", ".gitattributes", ".editorconfig")
            or path.startswith(".github/ISSUE_TEMPLATE/")
            or path == ".github/workflows/teakit-results.yml"
            or (ignore_teakit_tests and path.startswith("test/teakit/"))
        ):
            continue
        version_path = VERSION_PATH.search(path)
        # Anything else, including a removed version, can change the shared project graph.
        if not version_path or version_path.group(1) not in versions:
            return sorted(versions)
        selected.add(version_path.group(1))
    return sorted(selected)


def read_properties(path):
    properties = {}
    for line in path.read_text().splitlines():
        line = line.strip()
        if line and not line.startswith(("#", "!")) and "=" in line:
            key, value = line.split("=", 1)
            properties[key.strip()] = value.strip()
    return properties


def plan_builds(root, changes, common_task="compileJava", horizontal_jars=False, teakit_runner="none"):
    if common_task not in ("compileJava", "test", "none"):
        raise ValueError("common-task must be compileJava, test, or none")
    version_files = {p.parent.name: p for p in (root / "versions").glob("*/gradle.properties")}
    if not version_files:
        raise ValueError("No versions/*/gradle.properties found")

    jobs = []
    for version in selected_versions(version_files, changes, ignore_teakit_tests=teakit_runner != "none"):
        if not re.fullmatch(r"[0-9][A-Za-z0-9._-]*", version):
            raise ValueError(f"Invalid version directory: {version}")
        properties = read_properties(version_files[version])
        enabled = {v.strip() for v in properties.get("project.enabled-loaders", "").split(",") if v.strip()}
        if not enabled or enabled - set(LOADERS):
            raise ValueError(f"Invalid project.enabled-loaders for {version}")
        loaders = [loader for loader in LOADERS if loader in enabled]
        for loader in loaders:
            if not any((root / loader / name).is_file() for name in ("build.gradle.kts", "build.gradle")):
                raise ValueError(f"Missing build file for {version}-{loader}")
        java = properties.get("project.build-java") or properties.get("project.java", "")
        if not re.fullmatch(r"[0-9]+", java):
            raise ValueError(f"Missing or invalid build Java for {version}")

        # One job builds every loader of a version, so Gradle starts and sets up once.
        merge = horizontal_jars and len(loaders) > 1
        jobs.append({
            "name": version,
            "version": version,
            "loaders": ",".join(loaders),
            "java": str(max(25 if merge else 21, int(java))),
            "common": common_task,
            "merge": merge,
            "artifacts": "\n".join(f"{loader}/versions/{version}/build/libs/*.jar" for loader in loaders),
        })
    return jobs


def version_key(version):
    match = re.fullmatch(r"([0-9]+(?:\.[0-9]+)*)(?:-(pre|rc)-?([0-9]+))?", version)
    if not match:
        raise ValueError(f"Unsupported Minecraft version ordering: {version}")
    numbers, stage, revision = match.groups()
    return tuple(map(int, numbers.split("."))), {"pre": 0, "rc": 1, None: 2}[stage], int(revision or 0)


def split_canary(jobs):
    """Run each loader's newest version and the older canary lines before the rest."""
    loaders = {loader for job in jobs for loader in job["loaders"].split(",")}
    latest = {
        loader: max((job["version"] for job in jobs if loader in job["loaders"].split(",")), key=version_key)
        for loader in loaders
    }
    canary = [
        job for job in jobs
        if job["version"] in CANARY_VERSIONS
        or any(latest[loader] == job["version"] for loader in job["loaders"].split(","))
    ]
    return canary, [job for job in jobs if job not in canary]


def plan_teakit(root, changes, runner="none", loaders="fabric"):
    if runner not in ("none", "gradle", "wrapper"):
        raise ValueError("teakit-runner must be none, gradle, or wrapper")
    if runner == "none":
        return []
    requested = loaders.split(",")
    if not requested or len(set(requested)) != len(requested) or set(requested) - set(LOADERS):
        raise ValueError("teakit-loaders must contain distinct supported loaders")
    if not any((root / "test/teakit").rglob("*.test.ts")):
        raise ValueError("TeaKit is enabled but test/teakit contains no tests")
    if runner == "wrapper" and not (root / "teakitw").is_file():
        raise ValueError("TeaKit wrapper is missing")
    candidates = {job["version"]: job for job in plan_builds(root, None, common_task="none")}
    latest = candidates[max(candidates, key=version_key)]
    if set(requested) - set(latest["loaders"].split(",")):
        raise ValueError(f"Requested TeaKit loaders are not enabled for {latest['version']}")
    if not (
        (changes is not None and any(path.startswith("test/teakit/") for path in changes))
        or latest["version"] in selected_versions(candidates, changes)
    ):
        return []
    return [
        {"name": f"{latest['version']}-{loader}", "version": latest["version"], "loaders": loader, "java": latest["java"]}
        for loader in requested
    ]


def main():
    # The build to plan, relative to the repository root: its versions/ and loader build files.
    root = Path(os.environ.get("PLAN_ROOT") or ".")
    changes = changed_files(Path.cwd(), os.environ["EVENT_NAME"], os.environ.get("BASE_REF", ""), os.environ.get("BEFORE_SHA", ""))
    horizontal = os.environ.get("HORIZONTAL_JARS", "false")
    if horizontal not in ("true", "false"):
        raise ValueError("horizontal-jars must be true or false")
    teakit_runner = os.environ.get("TEAKIT_RUNNER", "none")
    jobs = plan_builds(root, changes, os.environ.get("COMMON_TASK", "compileJava"), horizontal == "true", teakit_runner)
    if root != Path("."):
        for job in jobs:
            job["artifacts"] = "\n".join(f"{root}/{line}" for line in job["artifacts"].splitlines())
    canary, rest = split_canary(jobs)
    teakit = plan_teakit(root, changes, teakit_runner, os.environ.get("TEAKIT_LOADERS", "fabric"))
    with Path(os.environ["GITHUB_OUTPUT"]).open("a") as output:
        output.write("canary=" + json.dumps(canary, separators=(",", ":")) + "\n")
        output.write("rest=" + json.dumps(rest, separators=(",", ":")) + "\n")
        output.write("teakit=" + json.dumps(teakit, separators=(",", ":")) + "\n")
    if jobs:
        print("Canary builds: " + ", ".join(job["name"] for job in canary))
        print("Remaining builds: " + (", ".join(job["name"] for job in rest) or "none"))
    else:
        print("No build inputs changed")


if __name__ == "__main__":
    main()
