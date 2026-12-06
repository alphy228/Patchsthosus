#!/usr/bin/env python3
"""Run with JAVA_HOME set to JDK 17+: python3 tests/integration.py /path/to/server-release.jar.

Builds an isolated probe plugin, starts the actual server in a temporary directory,
checks DataPatch discovery/rollback and the real 30-second game-over grace period.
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

with tempfile.TemporaryDirectory(prefix="patchsthosus-integration-") as directory:
    tmp = Path(directory)
    mods = tmp / "config/mods"
    mods.mkdir(parents=True)
    shutil.copy2(plugin, mods / plugin.name)
    classes = tmp / "classes"
    classes.mkdir()
    subprocess.run([binary("javac"), "-cp", os.pathsep.join([str(server), str(plugin)]),
                    "-d", str(classes), str(root / "tests/fixtures/Probe.java")], check=True)
    shutil.copy2(root / "tests/fixtures/probe-plugin.json", classes / "plugin.json")
    subprocess.run([binary("jar"), "cf", str(mods / "probe.jar"), "-C", str(classes), "."], check=True)
    process = subprocess.Popen([binary("java"), "-jar", str(server)], cwd=tmp,
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                               stderr=subprocess.STDOUT, text=True, bufsize=1)
    lines = []
    def reader():
        for line in process.stdout:
            lines.append(line.rstrip())
            if "PROBE" in line or "Exception" in line:
                print(line.rstrip(), flush=True)
    threading.Thread(target=reader, daemon=True).start()
    def wait_for(marker, start=0, timeout=45):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            if any(marker in line for line in lines[start:]):
                return
            if process.poll() is not None:
                raise RuntimeError("Server exited unexpectedly: " + "\n".join(lines[-30:]))
            time.sleep(.1)
        raise RuntimeError("Timed out waiting for " + marker + "\n" + "\n".join(lines[-30:]))
    def command(text):
        process.stdin.write(text + "\n")
        process.stdin.flush()
    try:
        wait_for("Server loaded")
        command("probe-patch")
        wait_for("PROBE patch=")
        if not any("PROBE patch=PASS" in line for line in lines):
            raise RuntimeError("Resource visibility test failed")
        command("host")
        wait_for("Map loaded")
        before = len(lines)
        command("probe-rules")
        wait_for("PROBE gameover=false", before)
        time.sleep(32)
        before = len(lines)
        command("probe-rules")
        wait_for("PROBE gameover=true", before)
        print("PROBE integration=PASS")
    finally:
        try:
            command("exit")
            process.wait(timeout=5)
        except Exception:
            process.kill()
            process.wait()
