"""Run the P1 steganography panel baseline or comparison on a dedicated AVD."""

import argparse
import json
import re
import subprocess
from pathlib import Path

import emulator_p0
from emulator_p0 import APP, IME, LATIN, Device, entrances, inputs, require, sha
from first_chinese import verify_installed

TEST = APP + ".test"
RUNNER = TEST + "/androidx.test.runner.AndroidJUnitRunner"
BENCHMARK = "dev.zeroinput.ime.textstego.StegoPanelBenchmarkTest"
PANEL_CASES = {
    "opening": ("captureFirstOpenAndRepeatedOpen", {"first_open": 20, "reopen": 20, "reopen_instances": 1}, 180),
    "memory": (
        "captureVisibleAndHiddenMemory",
        {"memory_" + name: 5 for name in ("ordinary", "first_open", "first_close", "last_close", "hidden")},
        390,
    ),
}


class BenchmarkDevice(Device):
    def __init__(self, args):
        super().__init__(args)
        self.input_log = args.out.with_suffix(".instrumentation.log")

    def shell(self, command, **options):
        if not command.startswith("am instrument ") or "-e publicKeyRounds 60" not in command:
            return super().shell(command, **options)
        with self.input_log.open("xb") as stream:
            process = subprocess.run(self.command + ["shell", command], stdout=stream,
                                     stderr=subprocess.STDOUT, timeout=1200)
        require(process.returncode == 0, f"Input fixture transport failed. Inspect {self.input_log}")
        return self.input_log.read_text(encoding="utf-8", errors="replace").strip()


def read_panel_trial(device, stage, output, trial):
    device.home()
    device.shell("ime set " + LATIN)
    device.shell(f"settings put secure enabled_input_methods '{LATIN}:{IME};2051604481'")
    device.shell("am force-stop " + APP)
    method, _, timeout = PANEL_CASES[stage]
    command = ["shell", "am", "instrument", "-w", "-r", "-e", "publicStegoBenchmark", "true"]
    if trial is not None:
        command.extend(("-e", "publicStegoMemoryTrial", str(trial)))
    command.extend(("-e", "class", BENCHMARK + "#" + method, RUNNER))
    suffix = ".instrumentation.log" if trial is None else f".trial-{trial}.instrumentation.log"
    log = output.with_suffix(suffix)
    with log.open("xb") as stream:
        process = subprocess.run(device.command + command, stdout=stream, stderr=subprocess.STDOUT, timeout=timeout)
    text = log.read_text(encoding="utf-8", errors="replace")
    require(process.returncode == 0 and "OK (1 test)" in text and "INSTRUMENTATION_CODE: -1" in text,
            f"Visible platform fixture did not pass. Inspect {log}")
    for payload in re.findall(r"^INSTRUMENTATION_STATUS: stego_benchmark=([^\r\n]+)", text, re.MULTILINE):
        parts = dict(part.split("=", 1) for part in payload.split(","))
        yield {key: int(value) if value.isdecimal() else value for key, value in parts.items()}


def run_panel(device, stage, output, add, memory_trial):
    trials = (memory_trial,) if memory_trial is not None else range(1, 6) if stage == "memory" else (None,)
    expected = {case: 1 for case in PANEL_CASES[stage][1]} if memory_trial is not None else PANEL_CASES[stage][1]
    counts = {}
    for trial in trials:
        for row in read_panel_trial(device, stage, output, trial):
            case = row["case"]
            counts[case] = counts.get(case, 0) + 1
            if trial is not None:
                require(row.get("trial") == trial, f"Unexpected memory trial index: {row.get('trial')}")
            add(row)
    require(counts == expected, f"Unexpected fixture output counts: {counts}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--avd", required=True)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--app", required=True, type=Path)
    parser.add_argument("--fixture", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--memory-trial", type=int, choices=range(1, 6))
    parser.add_argument("stage", choices=("entrances", "inputs", *PANEL_CASES))
    args = parser.parse_args()
    if args.memory_trial is not None and args.stage != "memory":
        parser.error("--memory-trial applies only to the memory stage")
    device = BenchmarkDevice(args)
    hashes = {APP: sha(args.app), TEST: sha(args.fixture)}
    for package, expected_hash in hashes.items():
        verify_installed(device, package, expected_hash)
    with args.out.open("x", encoding="utf-8") as stream:
        def add(row):
            stream.write(json.dumps(row) + "\n")
            stream.flush()

        header = {"avd": device.name, "stage": args.stage, "sha256": hashes}
        if args.memory_trial is not None:
            header["memory_trial"] = args.memory_trial
        add(header)
        if args.stage == "entrances":
            wait = emulator_p0.until

            def wait_for_window(condition, timeout=12, pause=.025):
                return wait(condition, timeout=max(timeout, 30), pause=pause)

            emulator_p0.until = wait_for_window
            entrances(device, add)
        elif args.stage == "inputs":
            inputs(device, add)
        else:
            run_panel(device, args.stage, args.out, add, args.memory_trial)
        add({"complete": True})


if __name__ == "__main__":
    main()
