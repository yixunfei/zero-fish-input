"""Measure an idle device agent using the public test APK and an offline API 37 AVD."""

import argparse
import hashlib
import json
import re
import struct
import subprocess
import time
from collections import Counter, defaultdict
from pathlib import Path

from emulator_p0 import APP, SETTINGS, require

TEST = APP + ".test"
FIXTURE = TEST + "/dev.zeroinput.ime.ai.page.ExternalPageFixture"
SERVICE = APP + "/dev.zeroinput.ime.ai.device.DeviceAgentAccessibilityService"
SCROLL_STEPS = "public_device_agent_scroll_steps"
TRACE = "/data/local/tmp/zeroinput-public-agent-idle.trace"


class IncompleteTrace(ValueError):
    pass


def verify_installed(guest, package, expected):
    path = guest.shell(f"pm path {package}").removeprefix("package:")
    require(re.fullmatch(r"/data/app/[\w./=+~\-]+/base\.apk", path), "Unexpected installed APK path")
    require(guest.shell(f"sha256sum {path}").split()[0] == expected, "Installed APK mismatch")


def trace_counts(data):
    """Parse the ART V1 file header and single-clock records."""
    summary, marker, binary = data.partition(b"*end\n")
    if not marker or len(binary) < 32:
        raise IncompleteTrace("The ART trace has not been flushed")
    magic, version, offset = struct.unpack_from("<4sHH", binary)
    require((magic, version, offset) == (b"SLOW", 2, 32), "Unexpected ART trace encoding")
    require(b"data-file-overflow=false" in summary, "ART trace overflowed")
    record_count = int(re.search(rb"(?m)^num-method-calls=(\d+)$", summary)[1])
    records = binary[offset:]
    if len(records) < record_count * 10:
        raise IncompleteTrace("ART method records are still being written")
    require(len(records) == record_count * 10, "Unexpected ART record count")

    methods = {}
    method_table = summary.split(b"*methods\n", 1)[1]
    for row in method_table.splitlines():
        fields = row.split(b"\t", 3)
        owner, method = fields[1].replace(b"/", b"."), fields[2]
        name = None
        if owner.endswith(b".DeviceAgentAccessibilityService"):
            name = {b"onAccessibilityEvent": "events", b"metadataWindow": "metadata"}.get(method)
        elif owner.endswith(b".AccessibilityService") and method == b"getWindows":
            name = "windows"
        if name:
            methods[int(fields[0], 16)] = name

    inside_callback = defaultdict(int)
    counts = Counter(events=0, metadata=0, windows=0)
    for tid, event, _timestamp in struct.iter_unpack("<HII", records):
        name = methods.get(event & ~3)
        action = event & 3
        if name == "events":
            if action == 0:
                counts[name] += 1
                inside_callback[tid] += 1
            elif inside_callback[tid]:
                inside_callback[tid] -= 1
        elif name and action == 0 and inside_callback[tid]:
            counts[name] += 1
    return dict(counts)


class Guest:
    def __init__(self, args):
        self.command = [args.adb, "-s", args.serial]
        avd = self.adb("emu", "avd", "name").splitlines()[0].strip()
        require(args.serial.startswith("emulator-") and avd == args.avd and avd.startswith("ZeroInput_"),
                "Expected the named isolated ZeroInput AVD")
        require(self.shell("getprop ro.build.version.sdk") == "37", "Expected API 37")
        require("Active default network: none" in self.shell("dumpsys connectivity"),
                "The benchmark AVD must be offline")
        self.tick_hz = int(self.shell("getconf CLK_TCK"))

    def binary(self, *args):
        result = subprocess.run(self.command + list(args), capture_output=True, timeout=75)
        require(result.returncode == 0, f"ADB {args[0]} failed ({result.returncode})")
        return result.stdout

    def adb(self, *args):
        return self.binary(*args).decode("utf-8", "replace").strip()

    def shell(self, command):
        return self.adb("shell", command)

    def service_bound(self):
        state = self.shell("dumpsys activity services " + SERVICE)
        return any("ServiceRecord{" in line and SERVICE in line for line in state.splitlines()) and (
            "app=ProcessRecord{" in state and "hasBound=true" in state
        )

    def set_service(self, bound):
        if bound:
            self.shell(f"settings put secure enabled_accessibility_services {SERVICE}")
            self.shell("settings put secure accessibility_enabled 1")
        else:
            self.shell("settings delete secure enabled_accessibility_services")
            self.shell("settings put secure accessibility_enabled 0")
        deadline = time.monotonic() + 15
        while self.service_bound() != bound:
            require(time.monotonic() < deadline, "Accessibility service did not settle")
            time.sleep(.2)

    def sample_process(self):
        pid = self.shell("pidof " + APP)
        require(pid.isdecimal(), "Expected one application process")
        stat = self.shell(f"run-as {APP} cat /proc/{pid}/stat").rsplit(")", 1)[1].split()
        return pid, int(stat[19]), int(stat[11]) + int(stat[12]), int(stat[17])

    def public_scroll(self, steps):
        output = self.shell(f"am start -W --activity-single-top -n {FIXTURE} --ei {SCROLL_STEPS} {steps}")
        require("Status: ok" in output, "Public scroll fixture did not start")
        visible = self.shell("dumpsys activity activities | grep -im1 resumedactivity")
        require(FIXTURE in visible, "Public scroll fixture is not the resumed Activity")


def read_trace(guest):
    deadline = time.monotonic() + 10
    while True:
        size = int(guest.shell(f"stat -c %s {TRACE}"))
        require(size <= 64 * 1024 * 1024, "Unexpected ART trace size")
        try:
            if size < 32:
                raise IncompleteTrace("Missing ART header")
            return trace_counts(guest.binary("exec-out", "cat", TRACE))
        except (IncompleteTrace, struct.error, IndexError):
            if time.monotonic() >= deadline:
                raise
            time.sleep(.25)


def observe(guest, steps, duration, profiled):
    pid, start_tick, cpu_before, threads_before = guest.sample_process()
    if profiled:
        require(guest.shell(f"test ! -e {TRACE} && echo absent") == "absent", "Trace path already exists")
        guest.shell(f"am profile start --clock-type wall --profiler-output-version 1 {pid} {TRACE}")
    try:
        start = time.monotonic()
        if steps:
            guest.public_scroll(steps)
        time.sleep(max(0, duration - (time.monotonic() - start)))
        elapsed_ms = round((time.monotonic() - start) * 1000)
    finally:
        if profiled:
            try:
                guest.shell(f"am profile stop {pid}")
                counts = read_trace(guest)
            finally:
                guest.shell(f"rm -f -- {TRACE}")
    end_pid, end_tick, cpu_after, threads_after = guest.sample_process()
    require((pid, start_tick) == (end_pid, end_tick), "Application process changed during sampling")
    counters = counts if profiled else {"cpu_ms": (cpu_after - cpu_before) * 1000 / guest.tick_hz}
    return {"steps": steps, "duration_ms": elapsed_ms, "threads_before": threads_before,
            "threads_after": threads_after, **counters}


def experiment(guest, add, rounds):
    enabled = guest.shell("settings get secure accessibility_enabled")
    services = guest.shell("settings get secure enabled_accessibility_services")
    require(services in ("", "null"), "Use the isolated AVD without other accessibility services")
    try:
        guest.shell("am force-stop " + TEST)
        for trial in range(1, rounds + 1):
            for bound in (False, True) if trial % 2 else (True, False):
                guest.set_service(False)
                guest.shell("am force-stop " + APP)
                guest.shell("am start -W -n " + SETTINGS)
                guest.public_scroll(0)
                guest.set_service(bound)
                time.sleep(5)
                # An unbound, cached process may be frozen by Android before tracing.
                windows = [(0, 26, False), (180, 26, False)]
                if bound:
                    windows.append((24, 5, True))
                for steps, duration, profiled in windows:
                    row = observe(guest, steps, duration, profiled)
                    require(guest.service_bound() == bound, "Accessibility authorization changed mid-run")
                    if profiled:
                        require(row["events"] >= steps, "Unexpected number of public scroll events")
                    add({"trial": trial, "bound": bound, "profiled": profiled, **row})
    finally:
        guest.set_service(False)
        if enabled == "null":
            guest.shell("settings delete secure accessibility_enabled")
        else:
            guest.shell(f"settings put secure accessibility_enabled {int(enabled)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--app", required=True, type=Path)
    parser.add_argument("--fixture", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--rounds", type=int, choices=range(1, 7), default=3)
    args = parser.parse_args()
    guest = Guest(args)
    builds = {}
    for label, package, path in (("app", APP, args.app), ("fixture", TEST, args.fixture)):
        with path.open("rb") as stream:
            builds[label] = hashlib.file_digest(stream, "sha256").hexdigest()
        verify_installed(guest, package, builds[label])
    with args.out.open("x", encoding="utf-8") as stream:
        def add(row):
            stream.write(json.dumps(row) + "\n")
            stream.flush()

        add({"sha256": builds, "clock_ticks_per_second": guest.tick_hz})
        experiment(guest, add, args.rounds)
        add({"complete": True})


if __name__ == "__main__":
    main()
