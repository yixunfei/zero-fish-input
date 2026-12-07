"""Compare the fixed-suite host trial with the compiled Debug seven-character verse codec."""
import argparse
from collections import Counter
from hashlib import sha256
from io import BytesIO
import json
from math import ceil
import os
from pathlib import Path
from statistics import median
import subprocess
import sys
import tomllib

sys.path.insert(0, str(Path(__file__).resolve().parent))
import short_range_body as short
from binary_prototype import BIN, helper
from check_scene_kotlin import kotlin_classpath
from metrical_budget_probe import CREDENTIAL_OVERHEAD, original_bucket_frame
from metrical_probe import profile, samples, wrapped_size
from metrical_verse import MetricalVerse, VerseBanks, source_lines
from p2_theme_pools import FAMILY_INDEX
from prose_grammar_probe import expect_rejection
from prose_ngram import CapacityError
from scene_roundtrip import KEY, MODEL, ROOT, hash_parts, locked_calibration
from scene_word_model import load_model
from verse_scene_probe import parse, visible_bytes


def debug_classpath():
    jars = [kotlin_classpath(), ROOT / "security/build/intermediates/runtime_library_classes_jar/"
            "debug/bundleLibRuntimeToJarDebug/classes.jar"]
    catalog = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text(encoding="utf-8"))
    cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
    for library in ("bcprov", "tink"):
        group, artifact = catalog["libraries"][library]["module"].split(":")
        version = catalog["versions"][library]
        jar, = (cache / group / artifact / version).glob(f"*/{artifact}-{version}.jar")
        jars.append(jar)
    return os.pathsep.join(map(str, jars))


def debug_control(bodies, suite):
    assets = ROOT / "app/build/generated/verifiedWordingAssets/themed-verse"
    command = ["java", "-Xmx768m", "-cp", debug_classpath(), str(Path(__file__).with_name("SevenVerseControl.java")),
               str(assets), suite]
    batch = len(bodies).to_bytes(2) + b"".join(len(raw).to_bytes(2) + raw for _, raw in bodies)
    reply = BytesIO(subprocess.run(command, input=batch, stdout=subprocess.PIPE, check=True, timeout=900).stdout)
    for _ in bodies:
        header = reply.read(4)
        if len(header) != 4:
            raise ValueError("short Debug result")
        size, length = int.from_bytes(header[:2]), int.from_bytes(header[2:])
        data = reply.read(length)
        if len(data) != length or length > 16384 or (not size and length):
            raise ValueError("invalid Debug result")
        yield size, data.decode()
    if reply.read(1):
        raise ValueError("trailing Debug results")


def measure(text):
    lines = parse(text, 7)
    last = text.rsplit("\n", 1)[-1]
    families = [{FAMILY_INDEX[c] for c in line if c in FAMILY_INDEX} for line in lines]
    pairs = [bool(left & right) for left, right in zip(families, families[1:])]
    return {"bytes": len(text.encode()), "lines": len(lines), "distinct_lines": len(set(lines)),
            "first": sha256(text.split("\n", 1)[0].encode()).hexdigest(),
            "last": sha256(last.encode()).hexdigest(), "last_lines": (len(last) // 8),
            "within_links": sum(link for i, link in enumerate(pairs, 1) if i % 4),
            "between_links": sum(pairs[3::4])}


def top_digit(frame, radix):
    value = int.from_bytes(b"\x01" + frame, "big")
    count = 1
    while value >= radix:
        value //= radix
        count += 1
    return count, value


def compact_case(raw, tx, rx, suite, credential, bindings, models, controls):
    binary = ROOT / "tools/stego-vectors/target/release" / ("compact-verse-fixture" + BIN)
    try:
        packet = short.select(raw, *models[0], wrapped_size)
    except CapacityError:
        return {"status": "body-capacity"}, ""
    wire = helper([binary, "seal", suite], credential + bindings[0] + packet)
    if len(wire) != CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(len(packet)):
        raise ValueError("wrong compact bucket")
    try:
        poem = tx.render(wire)
    except CapacityError:
        count, _ = top_digit(wire, tx.radix)
        needed = visible_bytes(7, 4 * count)
        if needed <= 16384:
            raise ValueError("unexpected compact capacity rejection")
        return {"status": "carrier-capacity", "wire": len(wire), "required_bytes": needed}, ""
    extracted = rx.recover(poem)
    def open_wire(data, key=credential, binding=bindings[1]):
        return helper([binary, "open", suite], key + binding + data)
    opened = open_wire(extracted)
    if opened != packet or extracted != wire or short.open_packet(opened, *models[1]) != raw:
        raise ValueError("compact round trip mismatch")
    if controls:
        expect_rejection(lambda: open_wire(extracted, credential[::-1]))
        expect_rejection(lambda: open_wire(extracted, binding=bindings[1][::-1]))
        expect_rejection(lambda: open_wire(extracted[:-1]))
        changed = extracted[:-1] + bytes([extracted[-1] ^ 1])
        expect_rejection(lambda: open_wire(rx.recover(tx.render(changed))))
        expect_rejection(lambda: rx.recover(poem[:-1]))
    return {"status": "exact", "wire": len(wire), "mode": opened[0], **measure(poem)}, poem


def summarize(rows, suite, radix):
    short_rows = [r for r in rows if r["short"]]
    for name in ("control", "compact"):
        successful = [r[name] for r in short_rows if r[name]["status"] == "exact"]
        if successful:
            sizes = sorted(r["bytes"] for r in successful)
            print(name, "short exact", len(sizes), "/", len(short_rows), "median / P95 UTF-8 bytes",
                  median(sizes), sizes[ceil(.95 * len(sizes)) - 1])
        for size in sorted({r["wire"] for r in successful}):
            endings = Counter(r["last"] for r in successful if r["wire"] == size)
            print(name, size, "B: distinct endings / messages", len(endings), "/", endings.total())
            if name == "compact":
                header = bytes([1, 1 if suite == "shared" else 2])
                bounds = [top_digit(header + bytes([b]) * (size - 2), radix) for b in (0, 255)]
                print("  (stanzas, last digit) at both extremes:", bounds)
    long_rows = [r for r in rows if not r["short"]]
    print("long", Counter((r["control"]["status"], r["compact"]["status"]) for r in long_rows))
    for row in long_rows:
        if row["control"]["status"] == "exact" and row["compact"]["status"] == "carrier-capacity":
            print(row["id"], "Debug bytes / required compact bytes", row["control"]["bytes"], row["compact"]["required_bytes"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("corpus", type=Path)
    parser.add_argument("suite", choices=CREDENTIAL_OVERHEAD)
    parser.add_argument("output", type=Path)
    parser.add_argument("--public-example", action="store_true", help="display the first public candidate for reading")
    args = parser.parse_args()
    if args.output.exists():
        raise FileExistsError(args.output)
    corpus_hash, calibration = locked_calibration(args.corpus)
    short_bodies = [(f"short-{n}-{i:02d}", raw) for n, group in samples().items() for i, raw in enumerate(group)]
    bodies = short_bodies + [(meta["id"], raw) for meta, raw in calibration]
    control = list(debug_control(bodies, args.suite))
    print(f"{args.suite}: {len(control)} Debug results", flush=True)
    tx, rx = (MetricalVerse(VerseBanks(source_lines()), 64) for _ in range(2))
    bindings = [profile(hash_parts(route.banks.profile_parts()), route.choices) for route in (tx, rx)]
    models = [load_model(MODEL.read_bytes()) for _ in range(2)]
    credential = KEY if args.suite == "shared" else b"public host fixture only".ljust(32, b"!")
    rows = []
    for i, ((sample, raw), (size, old)) in enumerate(zip(bodies, control, strict=True)):
        compact, new = compact_case(raw, tx, rx, args.suite, credential, bindings, models, i == 0)
        baseline = ({"status": "exact", "wire": size, **measure(old)} if old else
                    {"status": "carrier-capacity" if size else "body-capacity", "wire": size})
        row = {"id": sample, "short": i < len(short_bodies), "original": len(raw),
               "sha256": sha256(raw).hexdigest(), "control": baseline, "compact": compact}
        rows.append(row)
        # Predetermined public examples, printed only on explicit runs of this research tool.
        if i == 0 and args.public_example:
            print(f"First public candidate ({sample}):\n{new}", flush=True)
    summarize(rows, args.suite, tx.radix)
    with args.output.open("x", encoding="utf-8") as out:
        json.dump({"calibration": corpus_hash, "suite": args.suite, "rows": rows}, out, indent=2)


if __name__ == "__main__":
    main()
