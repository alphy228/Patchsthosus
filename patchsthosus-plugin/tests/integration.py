#!/usr/bin/env python3
"""Run with JAVA_HOME set to JDK 17+: python3 tests/integration.py /path/to/server-release.jar.

Builds an isolated probe plugin, starts the actual server in a temporary directory,
and checks:
  1. DataPatch resource visibility discovery/rollback/fail-open
  2. Default xcorekastil=false, 10s=false leaves vanilla canGameOver=true untouched
  3. Persistent Core.settings storage across server process restarts
  4. xcorekastil=true + 10s=true keeps canGameOver=false (even against rogue rule edits),
     blocks gameover during the first 10 seconds when all cores die, and flips
     canGameOver=true + fires GameOverEvent once the 10-second window passes
  5. xcorekastil=true + 10s=false holds canGameOver=false while alive and immediately
     flips canGameOver=true + fires GameOverEvent when vanilla gameover conditions hit.
No existing server configuration or maps are modified.
"""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import time

root = Path(__file__).resolve().parent.parent
if len(sys.argv) != 2:
    raise SystemExit(__doc__)
server = Path(sys.argv[1]).resolve()
plugin = root / "build/libs/patchsthosus-plugin.jar"
if not server.is_file() or not plugin.is_file():
    raise SystemExit("Server jar or built plugin jar missing; run ./gradlew jar first.")
java_home = Path(os.environ.get("JAVA_HOME", ""))


def binary(name):
    return str(java_home / "bin" / name) if os.environ.get("JAVA_HOME") else name


def start_server(cwd):
    process = subprocess.Popen(
        [binary("java"), "-jar", str(server)],
        cwd=cwd,
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
        bufsize=1,
    )
    lines = []

    def reader():
        for line in process.stdout:
            clean = line.rstrip()
            lines.append(clean)
            if "PROBE" in clean or "[Patchsthosus]" in clean or "Exception" in clean:
                print(clean, flush=True)

    threading.Thread(target=reader, daemon=True).start()

    def wait_for(marker, start=0, timeout=45):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            for line in lines[start:]:
                if marker in line:
                    return line
            if process.poll() is not None:
                raise RuntimeError("Server exited unexpectedly:\n" + "\n".join(lines[-30:]))
            time.sleep(0.1)
        raise RuntimeError(f"Timed out waiting for {marker!r}:\n" + "\n".join(lines[-30:]))

    def command(text):
        process.stdin.write(text + "\n")
        process.stdin.flush()

    def stop():
        try:
            command("exit")
            process.wait(timeout=5)
        except Exception:
            process.kill()
            process.wait()

    return lines, wait_for, command, stop


with tempfile.TemporaryDirectory(prefix="patchsthosus-integration-") as directory:
    tmp = Path(directory)
    mods = tmp / "config/mods"
    mods.mkdir(parents=True)
    shutil.copy2(plugin, mods / plugin.name)
    classes = tmp / "classes"
    classes.mkdir()
    subprocess.run(
        [
            binary("javac"),
            "-cp",
            os.pathsep.join([str(server), str(plugin)]),
            "-d",
            str(classes),
            str(root / "tests/fixtures/Probe.java"),
        ],
        check=True,
    )
    shutil.copy2(root / "tests/fixtures/probe-plugin.json", classes / "plugin.json")
    subprocess.run([binary("jar"), "cf", str(mods / "probe.jar"), "-C", str(classes), "."], check=True)

    # Phase 1: Resource visibility, default off behavior, and saving settings
    lines, wait_for, command, stop = start_server(tmp)
    try:
        wait_for("Server loaded")

        before = len(lines)
        command("probe-patch")
        wait_for("PROBE patch=", before)
        if not any("PROBE patch=PASS" in line for line in lines[before:]):
            raise RuntimeError("Resource visibility test failed")

        # Verify default is false/false and does not alter canGameOver
        before = len(lines)
        command("xcorekastil")
        wait_for("xcorekastil=false, 10s-start-grace=false", before)

        before = len(lines)
        command("host")
        wait_for("Map loaded", before)

        before = len(lines)
        command("probe-rules")
        wait_for("PROBE gameover=true stateGameOver=false", before)

        # Enable both persistent options and shut down to verify persistence across restarts
        before = len(lines)
        command("xcorekastil true true")
        wait_for("Saved: xcorekastil=true, 10s-start-grace=true", before)
    finally:
        stop()

    # Phase 2: Restart server on same config directory; verify persistence, 10s grace, and gameover control
    lines, wait_for, command, stop = start_server(tmp)
    try:
        wait_for("Server loaded")

        before = len(lines)
        command("xcorekastil")
        wait_for("Status: xcorekastil=true, 10s-start-grace=true", before)

        before = len(lines)
        command("host")
        wait_for("Map loaded", before)

        # Should start with canGameOver=false
        before = len(lines)
        command("probe-rules")
        wait_for("PROBE gameover=false stateGameOver=false", before)

        # Rogue plugin/processor flipping canGameOver=true must be clamped back to false
        before = len(lines)
        command("probe-rogue-enable")
        wait_for("PROBE rogue-mutated=true", before)
        time.sleep(0.25)
        before = len(lines)
        command("probe-rules")
        wait_for("PROBE gameover=false stateGameOver=false", before)

        # Kill all player cores ~1s into match: 10s grace must prevent gameover
        before = len(lines)
        command("probe-kill-cores")
        wait_for("remaining=0", before)
        time.sleep(2.0)
        before = len(lines)
        command("probe-rules")
        wait_for("PROBE gameover=false stateGameOver=false cores=0 events=0", before)

        # After 10s total playing time elapses, XCORE must set canGameOver=true and fire GameOverEvent
        wait_for("PROBE event=GameOver count=1 canGameOver=true", timeout=15)

        # Phase 3: Disable 10s grace (xcorekastil=true, 10s=false) and verify immediate gameover on core death
        before = len(lines)
        command("xcorekastil true false")
        wait_for("Saved: xcorekastil=true, 10s-start-grace=false", before)

        before = len(lines)
        command("stop")
        time.sleep(0.3)
        before = len(lines)
        command("host")
        wait_for("Map loaded", before)
        time.sleep(0.3)

        before = len(lines)
        command("probe-rules")
        wait_for("PROBE gameover=false stateGameOver=false", before)

        before = len(lines)
        command("probe-kill-cores")
        wait_for("PROBE event=GameOver count=2 canGameOver=true", before, timeout=3)

        print("PROBE integration=PASS")
    finally:
        stop()
