"""Offline paired ablation on the public calibration set and the saved compiled Debug control."""
import argparse
from collections import Counter
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
from binary_prototype import BIN, helper
from check_scene_kotlin import kotlin_classpath, next_field
from compact_pair_probe import measure
from metrical_budget_probe import CREDENTIAL_OVERHEAD, original_bucket_frame
from metrical_probe import samples, wrapped_size
from metrical_verse import MetricalVerse, VerseBanks, source_lines
from prose_grammar_probe import expect_rejection
from prose_ngram import CapacityError
from scene_roundtrip import KEY, MODEL, PROFILE_DIGESTS, ROOT, hash_parts, locked_calibration, route_digest
from scene_word_model import decode_body, encode_body, load_model
from verse import Resources
from verse_scene_probe import FrozenVerse


CHOICES = (1, 8, 16, 64)
THRESHOLD = 256  # Complete compact envelope, including nonce, padding and tag.


def routes():
    high = FrozenVerse(7, Resources().seven)
    high_hash = route_digest("7-frozen", high)
    banks = VerseBanks(source_lines())
    bank_hash = hash_parts(banks.profile_parts())
    if (high_hash.hex() != PROFILE_DIGESTS["7-frozen"] or
            bank_hash.hex() != "f9ff0b2e3ebfc8c6620fdda6f6a23acaf7516d659c46b7c888326ff1b5a10694"):
        raise ValueError("unexpected public calibration table")
    # One experimental binding lets all surface arms receive identical authenticated bytes.
    binding = hash_parts(("host/compact-surface-ablation/v1", high_hash, bank_hash, bytes(CHOICES),
                          THRESHOLD.to_bytes(2), "ZWC1/5-6-7"))
    return {"high": high, **{str(k): MetricalVerse(banks, k) for k in CHOICES}}, binding


def size_class(size):
    return "64" if size <= THRESHOLD else "high"


def auto_extract(text, receiver, suite):
    candidates = []
    minimum = CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(1)
    maximum = CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(2048)
    header = bytes([1, 1 if suite == "shared" else 2])
    for name in ("64", "high"):
        try:
            wire = receiver[name].recover(text)
        except ValueError:
            continue
        if (size_class(len(wire)) == name and minimum <= len(wire) <= maximum and
                (len(wire) - minimum) % 64 == 0 and wire.startswith(header) and
                receiver[name].render(wire) == text):
            candidates.append(wire)
    if len(candidates) != 1:
        raise ValueError("no unique length-consistent canonical surface")
    return candidates[0]


def checked_surface(name, tx, rx, wire):
    try:
        text = tx[name].render(wire)
    except CapacityError:
        return None
    extracted = rx[name].recover(text)
    if extracted != wire or rx[name].render(extracted) != text:
        raise ValueError("surface mismatch")
    return text


def validate_body(raw):
    if not 1 <= len(raw) <= 2048 or b"\0" in raw:
        raise ValueError("invalid public UTF-8 body")
    raw.decode("utf-8")


def compress(raw, model):
    validate_body(raw)
    try:
        return encode_body(raw, *model)
    except CapacityError:
        return None


def gated_body(raw, compressed):
    if compressed is None or len(compressed) >= len(raw):
        return "seal-raw", raw
    return "seal-compressed", compressed


def read_gated(opened, model):
    if not opened or opened[0] not in (0, 1):
        raise ValueError("missing authenticated mode")
    restored = opened[1:] if opened[0] else decode_body(opened[1:], *model)
    validate_body(restored)
    return restored


def check_gate(raw, compressed, model, crypt):
    op, body = gated_body(raw, compressed)
    wire = crypt(op, body)
    opened = crypt("open-gated", wire)
    if not opened or opened[0] != (op == "seal-raw") or opened[1:] != body:
        raise ValueError("authenticated bypass flag or body mismatch")
    if read_gated(opened, model) != raw or len(body) > len(raw):
        raise ValueError("body expansion or recovery mismatch")
    return wire, op


def gate_controls(model, decoder, crypt, suite):
    if gated_body(b"x", b"y")[0] != "seal-raw" or gated_body(b"xx", b"y")[0] != "seal-compressed":
        raise ValueError("gate comparison")
    for size in (1, 28, 29, 92, 93, 2048):
        raw = (b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ" * 57)[:size]
        wire, _ = check_gate(raw, compress(raw, model), decoder, crypt)
        raw_wire = crypt("seal-raw", raw)
        if (crypt("open-gated", raw_wire) != b"\x01" + raw or
                len(raw_wire) != CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(size) or
                len(wire) > len(raw_wire)):
            raise ValueError("bypass bucket boundary")
    expect_rejection(lambda: crypt("open", raw_wire))
    expect_rejection(lambda: crypt("open-gated", crypt("seal", raw)))
    expect_rejection(lambda: crypt("open-gated", raw_wire[:-1] + bytes([raw_wire[-1] ^ 1])))
    expect_rejection(lambda: crypt("seal-raw", b"x" * 2049))
    for invalid in (b"", b"\0", b"\xff", b"x" * 2049):
        expect_rejection(lambda: compress(invalid, model))
    for invalid in (b"\0", b"\xff"):
        expect_rejection(lambda: read_gated(crypt("open-gated", crypt("seal-raw", invalid)), decoder))


def check_threshold(tx, rx, crypt, suite):
    if [size_class(n) for n in (255, 256, 257)] != ["64", "64", "high"]:
        raise ValueError("routing boundary")
    for size, selected, other in ((156, "64", "high"), (157, "high", "64")):
        packet = bytes(size)
        wire = crypt("seal", packet)
        if size_class(len(wire)) != selected:
            raise ValueError("unexpected route at a valid compact size boundary")
        poem = tx[selected].render(wire)
        if crypt("open", auto_extract(poem, rx, suite)) != packet:
            raise ValueError("threshold boundary mismatch")
        expect_rejection(lambda: auto_extract(tx[other].render(wire), rx, suite))
        expect_rejection(lambda: auto_extract(poem[:-1], rx, suite))


def kotlin_check(packets, surfaces):
    def field(data):
        return len(data).to_bytes(2) + data
    batch = len(packets).to_bytes(2) + b"".join(field(p) for _, p in packets)
    batch += len(surfaces).to_bytes(2) + b"".join(b"\x07" + field(text.encode()) for text, _ in surfaces)
    assets = ROOT / "app/build/generated/verifiedWordingAssets/themed-verse"
    cmd = ["java", "-cp", kotlin_classpath(), str(Path(__file__).with_name("SceneBodyInterop.java")), str(MODEL), str(assets)]
    result = BytesIO(subprocess.run(cmd, input=batch, stdout=subprocess.PIPE, check=True, timeout=120).stdout)
    for raw, packet in packets:
        if next_field(result) != raw or next_field(result) != packet:
            raise ValueError("compressed body differs from Debug")
    for _, wire in surfaces:
        if next_field(result, 2548) != wire:
            raise ValueError("Debug surface differs")
    if result.read(1):
        raise ValueError("extra JVM result")


def measure_case(raw, packet, suite, crypt, tx, rx, decoder, jvm_surfaces):
    wire = crypt("seal", packet)
    if len(wire) != CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(len(packet)):
        raise ValueError("header-only bucket")
    result = {"packet": len(packet), "wire": len(wire), "surfaces": {}, "auto": size_class(len(wire))}
    for name in tx:
        text = checked_surface(name, tx, rx, wire)
        result["surfaces"][name] = measure(text) if text is not None else None
        if text is None:
            continue
        if name == "high":
            jvm_surfaces.append((text, wire))
        if name == result["auto"]:
            extracted = auto_extract(text, rx, suite)
            if extracted != wire or decode_body(crypt("open", extracted), *decoder) != raw:
                raise ValueError("automatic route recovery")
    # Other successful arms recovered exactly the same bytes via checked_surface.
    if result["surfaces"][result["auto"]] is None and any(result["surfaces"].values()):
        if decode_body(crypt("open", wire), *decoder) != raw:
            raise ValueError("authenticated body mismatch")
    gated, op = check_gate(raw, packet, decoder, crypt)
    expected = CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(min(len(packet), len(raw)))
    if len(gated) != expected or len(gated) > len(wire):
        raise ValueError("wrong gated envelope size")
    text = checked_surface("high", tx, rx, gated)
    result.update(bypass=op == "seal-raw", gated_wire=len(gated), gated_bytes=len(text.encode()) if text else None)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("corpus", type=Path)
    parser.add_argument("debug_report", type=Path, help="completed compact_pair_probe.py result for this suite")
    parser.add_argument("suite", choices=CREDENTIAL_OVERHEAD)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if args.output.exists():
        raise FileExistsError(args.output)
    lock, calibration = locked_calibration(args.corpus)
    previous = json.loads(args.debug_report.read_bytes())
    if previous["suite"] != args.suite or previous["calibration"] != lock:
        raise ValueError("wrong Debug control")
    bodies = [(f"short-{n}-{i:02d}", raw) for n, group in samples().items() for i, raw in enumerate(group)]
    bodies.extend((meta["id"], raw) for meta, raw in calibration)
    tx, binding = routes()
    rx, restored_binding = routes()
    if binding != restored_binding:
        raise ValueError("profile binding")
    key = KEY if args.suite == "shared" else b"public host fixture only".ljust(32, b"!")
    binary = ROOT / "tools/stego-vectors/target/release" / ("compact-verse-fixture" + BIN)
    def crypt(op, data):
        return helper([binary, op, args.suite], key + binding + data)
    model, decoder = (load_model(MODEL.read_bytes()) for _ in range(2))
    gate_controls(model, decoder, crypt, args.suite)
    check_threshold(tx, rx, crypt, args.suite)
    rows, jvm_packets, jvm_surfaces = [], [], []
    for (name, raw), old in zip(bodies, previous["rows"], strict=True):
        if old["id"] != name or old["sha256"] != sha256(raw).hexdigest():
            raise ValueError("unpaired Debug sample")
        packet = compress(raw, model)
        if packet is None or old["control"]["wire"] != wrapped_size(len(packet)):
            raise ValueError("expected a matching Debug body on the fixed public corpus")
        row = measure_case(raw, packet, args.suite, crypt, tx, rx, decoder, jvm_surfaces)
        row.update(id=name, original=len(raw), short=old["short"], debug=old["control"].get("bytes"),
                   previous_regression=old["control"]["status"] == "exact" and old["compact"]["status"] != "exact")
        jvm_packets.append((raw, packet))
        rows.append(row)
    kotlin_check(jvm_packets, jvm_surfaces)
    for group in (True, False):
        subset = [r for r in rows if r["short"] == group]
        print("short" if group else "long", {k: sum(r["surfaces"][k] is not None for r in subset) for k in tx},
              "auto", dict(Counter(r["auto"] for r in subset)), "bypassed", sum(r["bypass"] for r in subset))
    with args.output.open("x", encoding="utf-8") as output:
        json.dump({"calibration": lock, "suite": args.suite, "jvm_packets": len(jvm_packets),
                   "jvm_surfaces": len(jvm_surfaces), "rows": rows}, output, indent=2)


if __name__ == "__main__":
    main()
