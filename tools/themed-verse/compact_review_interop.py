"""Open public envelopes across the Rust and JVM review implementations in both directions."""
import argparse
from base64 import urlsafe_b64encode
from collections import Counter
from io import BytesIO
from pathlib import Path
import subprocess
import sys
import zlib

sys.path.insert(0, str(Path(__file__).resolve().parent))
from binary_prototype import BIN, deflate, helper
from compact_pair_probe import debug_classpath
from compact_review_body import read_packet, review_dictionary, select_packet, word_packet_or_none
from compact_surface_ablation import kotlin_check
from metrical_budget_probe import CREDENTIAL_OVERHEAD, original_bucket_frame
from metrical_probe import samples
from prose_grammar_probe import expect_rejection
from scene_roundtrip import MODEL, ROOT, locked_calibration
from scene_word_model import load_model
from verse import Resources
from verse_scene_probe import FrozenVerse


def field(value):
    return len(value).to_bytes(2, "big") + value


def jvm(cases):
    command = ["java", "-Xmx512m", "-cp", debug_classpath(), str(Path(__file__).with_name("CompactSevenReview.java")),
               str(ROOT / "app/build/generated/verifiedWordingAssets/themed-verse")]
    data = len(cases).to_bytes(2, "big") + b"".join(bytes([op, suite]) + field(text) + field(value)
                                                  for op, suite, text, value in cases)
    pipe = BytesIO(subprocess.run(command, input=data, stdout=subprocess.PIPE, check=True, timeout=600).stdout)
    results = []
    for _ in cases:
        prefix = pipe.read(2)
        size = int.from_bytes(prefix, "big")
        value = pipe.read(size)
        if len(prefix) != 2 or len(value) != size or size > 2200:
            raise ValueError("invalid JVM reply")
        results.append(value)
    if pipe.read(1):
        raise ValueError("trailing JVM result")
    return results


def rust(op, suite, key, data):
    binary = ROOT / "tools/stego-vectors/target/release" / ("compact-verse-fixture" + BIN)
    return helper([binary, "review-" + op, suite], field(key) + data)


def credentials(suite):
    if suite == "shared":
        keys = [bytes(i % 256 for i in range(n)) for n in (32, 37, 512)]
        return [(key, urlsafe_b64encode(key).rstrip(b"=")) for key in keys]
    keys = [s.encode() for s in ("甲", " e\u0301\r\n𠀋🙂 ", "文" * 341 + "x")]
    return [(key, key) for key in keys]


def controls(suite, number):
    key, text = credentials(suite)[0]
    packets = [bytes(i % 256 for i in range(size)) for size in (1, 28, 29, 92, 93, 2048)]
    wires = jvm([(1, number, text, p) for p in packets])
    other = [rust("seal", suite, key, p) for p in packets]
    for p, wire, independent in zip(packets, wires, other, strict=True):
        expected = CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(len(p))
        if len(wire) != expected or len(independent) != expected or rust("open", suite, key, wire) != p:
            raise ValueError("envelope boundary mismatch")
    if jvm([(2, number, text, wire) for wire in other]) != packets:
        raise ValueError("JVM envelope boundary mismatch")
    wire = other[1]
    nonce_offset = 2 if suite == "shared" else 18
    damaged = [wire[:-1], wire + bytes(64)]
    for pos in {0, 1, 2, nonce_offset, nonce_offset + 24, len(wire) - 1}:
        changed = bytearray(wire)
        changed[pos] ^= 1
        damaged.append(bytes(changed))
    for item in damaged:
        expect_rejection(lambda: rust("open", suite, key, item))
    cases = [(2, number, text, item) for item in damaged]
    wrong, wrong_text = credentials(suite)[1]
    cases.append((2, number, wrong_text, wire))
    expect_rejection(lambda: rust("open", suite, wrong, wire))
    binary = ROOT / "tools/stego-vectors/target/release" / ("compact-verse-fixture" + BIN)
    # A valid AEAD from the older public harness with the same suite and factor, under another binding.
    factor = bytes(range(32)) if suite == "shared" else b"x" * 32
    previous_binding = bytes.fromhex("5ed427bda86c05091edfad0768f0324c65322d7a6bdf0be0d00153ce40add216")
    mismatched = helper([binary, "seal", suite], factor + previous_binding + packets[1])
    factor_text = urlsafe_b64encode(factor).rstrip(b"=") if number == 1 else factor
    cases.append((2, number, factor_text, mismatched))
    expect_rejection(lambda: rust("open", suite, factor, mismatched))
    for item in ([b"x" * 31, b"x" * 513] if number == 1 else [b"", b"\x00", b"\xff", b"x" * 1025]):
        expect_rejection(lambda: rust("seal", suite, item, b"x"))
    invalid_text = [text + b"=", b"x" * 42, text[:-1] + b"_"] if number == 1 else [b"\x00", b"\xff"]
    invalid_text.extend([b"", b"x" * 1025])
    cases.extend((1, number, item, b"x") for item in invalid_text)
    cases.extend((2, number, text, item) for item in (b"", bytes(2201)))
    cases.append((2, number, text, wire))
    if jvm(cases) != [b""] * (len(cases) - 1) + [packets[1]]:
        raise ValueError("JVM batch rejection or subsequent valid case mismatch")
    if suite == "passphrase":
        for left, right in [("é", "e\u0301"), ("甲", "甲 "), ("a" * 32 + "x", "a" * 32 + "y")]:
            phrase_wire = rust("seal", suite, left.encode(), b"x")
            if jvm([(2, number, right.encode(), phrase_wire)]) != [b""]:
                raise ValueError("distinct password texts merged")
    else:
        first = bytes(range(32))
        long_wire = rust("seal", suite, first + b"\0", b"x")
        if jvm([(2, number, urlsafe_b64encode(first).rstrip(b"="), long_wire)]) != [b""]:
            raise ValueError("distinct key widths merged")


def check_body_controls(suite, number, model, dictionary):
    key, text = credentials(suite)[0]
    raw = "繁體𠀋🙂e\u0301\r\n".encode()
    header = b"\x04" + len(raw).to_bytes(2, "big")
    gb = raw.decode().encode("gb18030")
    good = header + deflate(gb, dictionary)
    malformed = [good[:-1], good + b"\0", good[:1] + b"\0\1" + good[3:],
                 bytes([99]) + good[1:], header + zlib.compress(gb),
                 header + deflate(gb, b"other preset"), header + deflate(b"\xff", dictionary),
                 b"\x04\0\x01" + deflate(b"\0", dictionary),
                 b"\x04\0\x01" + deflate(b"x" * 2000, dictionary)]
    for packet in malformed:
        expect_rejection(lambda: read_packet(packet, model, dictionary))
    if read_packet(good, model, dictionary) != raw:
        raise ValueError("GB Unicode control")
    cases = [(4, number, text, rust("seal", suite, key, p)) for p in [good, *malformed]]
    if jvm(cases) != [raw] + [b""] * len(malformed):
        raise ValueError("authenticated JVM body controls")


def check_capacity_repair(surface, old_size, new_size):
    # The leading frame byte makes 2^(8 * old_size) the smallest possible rank.
    largest = max(map(len, surface.pools.groups))
    span = len(surface.opening) * largest ** (surface.max_lines - 1)
    if (1 << (8 * old_size)) < span or new_size > surface.guaranteed:
        raise ValueError("failed calibration sample did not cross the carrier bounds")


def run(folder, suite):
    number = 1 if suite == "shared" else 2
    controls(suite, number)
    bodies = [("short", f"short-{n}-{i:02d}", raw) for n, rows in samples().items() for i, raw in enumerate(rows)]
    _, long_rows = locked_calibration(folder)
    bodies.extend(("long", meta["id"], raw) for meta, raw in long_rows)
    bodies.append(("boundary", "boundary-max-utf8", "🙂".encode() * 512))
    keys = credentials(suite)
    tx = FrozenVerse(7, Resources().seven)
    rx = FrozenVerse(7, Resources().seven)
    encoder, decoder = (load_model(MODEL.read_bytes()) for _ in range(2))
    dictionary = review_dictionary()
    check_body_controls(suite, number, decoder, dictionary)
    packets = [select_packet(raw, encoder, dictionary, suite, tx.guaranteed) for _, _, raw in bodies]
    cases = [(3, number, keys[i % len(keys)][1], raw) for i, (_, _, raw) in enumerate(bodies)]
    java_wires = jvm(cases)
    rust_wires = [rust("seal", suite, keys[i % len(keys)][0], packet) for i, packet in enumerate(packets)]
    stats, surfaces, to_java, expected_java = Counter(), [], [], []
    unchanged, repairs = 0, []
    for i, ((group, name, raw), packet, a, b) in enumerate(zip(bodies, packets, java_wires, rust_wires, strict=True)):
        key, text = keys[i % len(keys)]
        expected_size = CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(len(packet))
        if a == b or len(a) != expected_size or len(b) != expected_size:
            raise ValueError("fresh sealed size mismatch")
        baseline = word_packet_or_none(raw, encoder)
        old_size = CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(len(baseline)) if baseline else None
        if baseline == packet:
            unchanged += 1
        elif packet[0] != 4 or (old_size is not None and (old_size <= tx.guaranteed or expected_size >= old_size)):
            raise ValueError("fallback enlarged the envelope or replaced a tie")
        if group == "boundary" and (baseline is not None or packet[0] != 4):
            raise ValueError("missing body-capacity boundary fixture")
        if name == "pg-23835":
            check_capacity_repair(tx, old_size, expected_size)
        sizes = []
        for sender, wire in [("JVM", a), ("Rust", b)]:
            poem = tx.render(wire)
            sizes.append(len(poem.encode()))
            recovered = rx.recover(poem)
            if recovered != wire or rx.render(recovered) != poem:
                raise ValueError("noncanonical public poem")
            if sender == "JVM":
                opened = rust("open", suite, key, recovered)
                if (opened[0] != packet[0] or (packet[0] != 4 and opened != packet) or
                        read_packet(opened, decoder, dictionary) != raw):
                    raise ValueError("Rust opened different body")
            else:
                to_java.append((4, number, text, recovered))
                expected_java.append(raw)
            surfaces.append((poem, wire))
            stats[sender, group] += 1
        if packet[0] == 4:
            repairs.append((name, len(baseline) if baseline else None, len(packet), expected_size, sizes))
    if jvm(to_java) != expected_java:
        raise ValueError("JVM opened different body")
    kotlin_check([], surfaces)
    print(suite, "exact poems by sender and group", dict(stats), "unchanged body packets", unchanged,
          "fallback (id, old/new packet, wire, poem bytes by sender)", repairs, "Kotlin extractions", len(surfaces))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("corpus", type=Path)
    parser.add_argument("suite", choices=CREDENTIAL_OVERHEAD)
    args = parser.parse_args()
    run(args.corpus, args.suite)
