"""Download a mod's build files, trying again when the network fails and only then."""

import os
from pathlib import Path
import re
import signal
import subprocess
import sys
import threading
import time
import uuid

PAUSES = (15, 60)  # Seconds before the second and third attempt.
SILENCE_LIMIT = 5 * 60  # Seconds without output. Some downloaders wait forever on a stalled connection.

# What Gradle, its wrapper, the loader toolchains, and teakitw print when the network fails. A missing file (404)
# isn't here: that is a wrong version in the mod, and trying again doesn't fix it.
NETWORK_ERROR = re.compile(
    r"java\.net\.(http\.)?(Http(Connect)?Timeout|SocketTimeout|Socket|Connect|UnknownHost|NoRouteToHost)Exception"
    r"|javax\.net\.ssl\.SSL\w*Exception"
    r"|NoHttpResponseException|ConnectionClosedException|ConnectionRequestTimeoutException"
    r"|\b(connect|connection|read|request) timed out"
    r"|connection (reset|refused)|temporary failure in name resolution"
    r"|remote host terminated the handshake|unexpected end of file from server|premature end of"
    r"|header parser received no bytes|GOAWAY|EOF reached while reading|java\.io\.IOException: closed"
    r"|(status code|response code:|unsuccessful status|HTTP Status Code:?) ?\(?(408|429|5\d\d)\b"
    r"|Failed to verify asset|Downloaded file has unexpected (size|checksum)"
    r"|teakitw: failed to (download|read) TeaKit runner",
    re.IGNORECASE,
)


def commands(version, loader, teakit_runner):
    properties = dict(
        line.split("=", 1) for line in Path("gradle.properties").read_text().splitlines()
        if "=" in line and not line.startswith("#")
    )
    gradle = [
        "./gradlew", "--no-daemon", "--console=plain", "--stacktrace",
        "--init-script", str(Path(__file__).with_name("download.gradle")),
        f"-Pmultiloader.target.versions={version}", f"-Pmultiloader.target.loaders={loader}",
        f"-DdownloadFiles.project=:{loader}:{version}",
    ]
    if teakit_runner != "none":
        # The test run adds TeaKit's mods to the game.
        gradle += ["-DdownloadFiles.game=true", f"-D{properties['mod.id'].strip()}.withTeaKit=true"]
    result = [[*gradle, "downloadFiles"]]
    if teakit_runner == "wrapper":
        result.append(["./teakitw", "--help"])
    return result


def kill_marked(marker):
    """Kills the command and everything it started. Gradle's daemon leaves the process group but keeps the environment."""
    for environ in Path("/proc").glob("[0-9]*/environ"):
        try:
            if marker.encode() in environ.read_bytes():
                os.kill(int(environ.parent.name), signal.SIGKILL)
        except OSError:
            pass  # It already exited, or belongs to someone else.


def attempt(command, silence):
    """Runs the command. Returns whether it worked and, when the network was the reason it didn't, what failed."""
    marker = f"DOWNLOAD_ATTEMPT={uuid.uuid4()}"
    name, value = marker.split("=")
    process = subprocess.Popen(
        command, env={**os.environ, name: value}, text=True, errors="replace",
        stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
    )
    errors = []
    last_output = time.monotonic()

    def read():
        nonlocal last_output
        for line in process.stdout:
            last_output = time.monotonic()
            print(line, end="", flush=True)
            if NETWORK_ERROR.search(line):
                errors.append(line.strip())

    reader = threading.Thread(target=read, daemon=True)
    reader.start()
    stalled = False
    while process.poll() is None:
        if time.monotonic() - last_output > silence:
            stalled = True
            kill_marked(marker)
        time.sleep(0.2)
    reader.join(10)
    process.stdout.close()
    if stalled:
        return False, f"no output for {silence} seconds"
    failed = process.returncode != 0
    return not failed, errors[-1] if failed and errors else None


def download(command, pauses=PAUSES, silence=SILENCE_LIMIT):
    """Returns False when the network failed every attempt."""
    attempts = len(pauses) + 1
    for number in range(1, attempts + 1):
        worked, error = attempt(command, silence)
        if worked:
            return True
        if error is None:
            # Not the network, so it isn't tried again. The build or test step hits the same problem and reports it.
            print("::notice::The files could not be prepared, and the network isn't why. The next steps show the reason.")
            return True
        error = error.replace("%", "%25")
        if number < attempts:
            pause = pauses[number - 1]
            print(f"::warning::Download attempt {number} of {attempts} failed, next one in {pause} seconds: {error}", flush=True)
            time.sleep(pause)
    print(
        f"::error title=Download failed::A download failed {attempts} times, so the mod was not built or tested. "
        f"This is a network problem, not a problem in the mod. Last error: {error}"
    )
    return False


def main():
    env = os.environ
    Path("gradlew").chmod(0o755)
    for command in commands(env["MC_VERSION"], env["LOADER"], env["TEAKIT_RUNNER"]):
        if not download(command):
            sys.exit(1)


if __name__ == "__main__":
    main()
