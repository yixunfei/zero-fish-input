"""Compare offline ZeroInput APKs with the screen off."""

import argparse
import csv
import hashlib
import json
import re
import time
from datetime import datetime
from pathlib import Path
from types import SimpleNamespace

from device_agent_idle import APP, SETTINGS, TEST, Guest, require, verify_installed


def installed_uid(guest):
    matches = re.findall(rf"(?m)^package:{re.escape(APP)} uid:(\d+)$",
                         guest.shell(f"pm list packages -U {APP}"))
    require(len(matches) == 1, "Expected one application UID")
    return matches[0]


def battery_snapshot(guest, uid):
    guest.shell("dumpsys batterystats --sync")
    rows = list(csv.reader(guest.shell(f"dumpsys batterystats -c {APP}").splitlines()))
    require(any(row[1:4] == ["0", "i", "vers"] for row in rows), "Missing battery stats version")
    clocks, = [row[4:] for row in rows if row[1:4] == ["0", "l", "bt"]]
    result = {"battery_ms": int(clocks[1]), "screen_off_ms": int(clocks[6]),
              "start_clock_ms": int(clocks[5]), "uid_cpu_ms": 0,
              "uid_network_bytes": 0, "uid_wakeup_alarms": 0,
              "uid_partial_wakelock_ms": 0, "uid_partial_wakelocks": 0}
    for row in rows:
        if row[1:3] != [uid, "l"]:
            continue
        kind, *fields = row[3:]
        if kind == "cpu":
            result["uid_cpu_ms"] += sum(map(int, fields[:2]))
        elif kind == "nt":
            result["uid_network_bytes"] += sum(map(int, fields[:4] + fields[10:12]))
        elif kind == "wua":
            result["uid_wakeup_alarms"] += int(fields[1])
        elif kind == "wl":
            index = fields.index("p", 2)
            result["uid_partial_wakelock_ms"] += int(fields[index - 1])
            result["uid_partial_wakelocks"] += int(fields[index + 1])
    return result


def await_state(check, reason):
    deadline = time.monotonic() + 20
    while not check():
        require(time.monotonic() < deadline, reason)
        time.sleep(.3)


def is_unlocked(guest):
    return "deviceLocked=0" in guest.shell("dumpsys trust")


def is_screen_off(guest):
    power = guest.shell("dumpsys power")
    if "mWakefulness=Asleep" not in power:
        return False
    default_display = re.search(r"\bmScreenState=(\w+)", guest.shell("dumpsys display"))
    return default_display is not None and default_display[1] == "OFF"


def wake_fixture(guest):
    guest.shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard; input keyevent KEYCODE_MENU")
    await_state(lambda: is_unlocked(guest), "Use an isolated test fixture without a device credential")


def compare_instance(args, guest, variant, artifact, fixture, trial, record):
    enabled = guest.shell("settings get secure accessibility_enabled")
    services = guest.shell("settings get secure enabled_accessibility_services")
    require(services in ("", "null"), "The fixture AVD must start with accessibility services off")
    require("UPDATES STOPPED" not in guest.shell("dumpsys battery"), "Fixture battery was already overridden")
    try:
        wake_fixture(guest)
        path, expected = artifact
        require("Success" in guest.adb("install", "-r", "-t", str(path)), "App install failed")
        verify_installed(guest, APP, expected)
        verify_installed(guest, TEST, fixture)
        guest.shell(f"am force-stop {APP}; am start -W -n {SETTINGS}")
        guest.public_scroll(0)
        guest.set_service(True)
        uid = installed_uid(guest)
        guest.shell("cmd battery unplug")
        guest.shell("input keyevent KEYCODE_SLEEP")
        await_state(lambda: is_screen_off(guest), "Expected screen-off idle")
        before = battery_snapshot(guest, uid)
        start = time.monotonic()
        print(f"{datetime.now().astimezone().isoformat(timespec='seconds')} "
              f"trial {trial} {variant}: screen off", flush=True)
        time.sleep(args.seconds)
        after = battery_snapshot(guest, uid)
        elapsed = round((time.monotonic() - start) * 1000)
        require(is_screen_off(guest) and guest.service_bound(), "Screen or service changed during the trial")
        require(before["start_clock_ms"] == after["start_clock_ms"], "Battery accounting reset during the trial")
        delta = {key: after[key] - before[key] for key in before if key != "start_clock_ms"}
        require(min(delta.values()) >= 0, "Battery counters moved backwards")
        require(delta["screen_off_ms"] >= (args.seconds - 1) * 1000 and
                abs(delta["battery_ms"] - delta["screen_off_ms"]) <= 1000,
                "Battery accounting did not observe the full screen-off window")
        record({"trial": trial, "variant": variant, "elapsed_ms": elapsed, **delta,
                "begin_counters": before, "end_counters": after})
    finally:
        try:
            guest.set_service(False)
            if enabled == "null":
                guest.shell("settings delete secure accessibility_enabled")
            else:
                guest.shell(f"settings put secure accessibility_enabled {int(enabled)}")
        finally:
            guest.shell("cmd battery reset")
            try:
                wake_fixture(guest)
            finally:
                guest.shell("input keyevent KEYCODE_HOME")


def file_hash(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def completed_trials(path, header, schedule):
    rows = [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]
    require(rows and rows[0] == header, "Resume requires the same APKs, fixture and interval")
    require(len(rows) <= len(schedule) + 1, "Output is already complete")
    for row, (trial, variant) in zip(rows[1:], schedule):
        require((row.get("trial"), row.get("variant")) == (trial, variant), "Invalid trial prefix")
    return len(rows) - 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--before", required=True, type=Path)
    parser.add_argument("--after", required=True, type=Path)
    parser.add_argument("--fixture", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--resume", action="store_true", help="Continue an interrupted output journal")
    parser.add_argument("--rounds", type=int, choices=range(1, 7), default=3)
    parser.add_argument("--seconds", type=int, choices=range(10, 1801), metavar="10..1800", default=1800)
    args = parser.parse_args()
    guest = Guest(SimpleNamespace(adb=args.adb, serial=args.serial, avd=args.avd))
    apps = {"before": (args.before, file_hash(args.before)), "after": (args.after, file_hash(args.after))}
    fixture = file_hash(args.fixture)
    header = {"sha256": {key: item[1] for key, item in apps.items()} | {"fixture": fixture},
              "seconds": args.seconds, "instances": 1}
    schedule = [
        (trial, variant) for trial in range(1, args.rounds + 1)
        for variant in (("before", "after") if trial % 2 else ("after", "before"))
    ]
    start = completed_trials(args.out, header, schedule) if args.resume else 0
    with args.out.open("a" if args.resume else "x", encoding="utf-8") as stream:
        def add(row):
            stream.write(json.dumps(row) + "\n")
            stream.flush()

        if not args.resume:
            add(header)
        for trial, variant in schedule[start:]:
            compare_instance(args, guest, variant, apps[variant], fixture, trial, add)
        add({"complete": True})


if __name__ == "__main__":
    main()
