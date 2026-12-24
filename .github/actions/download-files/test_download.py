import contextlib
import io
from pathlib import Path
import tempfile
import time
import unittest

from download import NETWORK_ERROR, download


class DownloadTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.runs = Path(directory.name) / "runs"

    def run_script(self, script, silence=30):
        """Runs a shell script as the download. $n is the attempt number."""
        output = io.StringIO()
        script = f"echo x >> '{self.runs}'; n=$(wc -l < '{self.runs}')\n{script}"
        with contextlib.redirect_stdout(output):
            worked = download(["bash", "-c", script], pauses=(0, 0), silence=silence)
        return worked, len(self.runs.read_text().splitlines()), output.getvalue()

    def test_a_failed_download_is_tried_again(self):
        worked, runs, output = self.run_script(
            '[ "$n" -ge 3 ] || { echo "Caused by: java.net.http.HttpTimeoutException: request timed out"; exit 1; }'
        )
        self.assertEqual((True, 3), (worked, runs))
        self.assertNotIn("::error", output)

    def test_a_lasting_network_failure_names_the_download(self):
        worked, runs, output = self.run_script('echo "> Read timed out"; exit 1')
        self.assertEqual((False, 3), (worked, runs))
        self.assertIn("::error title=Download failed::", output)
        self.assertIn("not a problem in the mod", output)

    def test_other_failures_are_left_to_the_build(self):
        for message in ("Could not find net.minecraftforge:forge:0.0.0.",
                        "java.lang.IllegalStateException: Failed to download net.minecraftforge:forge:0.0.0:userdev", "Received status code 404 from server: Not Found",
                        "Compilation failed; see the compiler output below."):
            with self.subTest(message):
                self.runs.unlink(missing_ok=True)
                worked, runs, output = self.run_script(f'echo "{message}"; exit 1')
                self.assertEqual((True, 1), (worked, runs))
                self.assertNotIn("::error", output)

    def test_a_stalled_download_is_stopped_with_its_background_processes(self):
        started = time.monotonic()
        # setsid leaves the process group, as Gradle's daemon does.
        worked, runs, _ = self.run_script('[ "$n" -ge 2 ] || { setsid sleep 60 & sleep 60; }', silence=1)
        self.assertEqual((True, 2), (worked, runs))
        self.assertLess(time.monotonic() - started, 20)

    def test_a_slow_download_that_keeps_reporting_is_left_alone(self):
        worked, runs, _ = self.run_script("for i in 1 2 3 4; do echo $i; sleep 0.5; done", silence=1)
        self.assertEqual((True, 1), (worked, runs))

    def test_known_network_errors(self):
        for line in (
            "> Could not GET 'https://maven.kaf.sh/a.pom'. Received status code 503 from server: Service Unavailable",
            "Caused by: java.io.IOException: Server returned HTTP response code: 502 for URL: https://example.com/a",
            "HTTP request to (https://example.com/a) returned unsuccessful status(429)",
            "   > Connect to maven.kaf.sh:443 failed: Connection refused",
            "java.net.UnknownHostException: maven.kaf.sh",
            "Caused by: java.io.EOFException: EOF reached while reading",
            "teakitw: failed to download TeaKit runner from Kaf Maven: https://maven.kaf.sh/a.jar",
        ):
            with self.subTest(line):
                self.assertRegex(line, NETWORK_ERROR)


if __name__ == "__main__":
    unittest.main()
