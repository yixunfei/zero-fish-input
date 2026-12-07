"""Measure compact verse budgets and check the original-bucket AEAD research candidate."""
from collections import Counter
from dataclasses import dataclass
from functools import lru_cache
from hashlib import shake_256
from math import ceil
from pathlib import Path
from statistics import median
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent))
import short_range_body as short
from binary_prototype import BIN, helper
from metrical_probe import profile, samples, wrapped_size
from metrical_verse import MetricalVerse, VerseBanks, source_lines
from prose_grammar_probe import expect_rejection
from scene_roundtrip import KEY, MODEL, ROOT, crypt, hash_parts
from scene_word_model import load_model, word_packets
from verse_scene_probe import visible_bytes

# Budget for a version byte and a credential/KDF/profile selector, plus XChaCha's nonce and tag.
# The password route also carries an independent Argon2id salt.
CREDENTIAL_OVERHEAD = {"shared": 2 + 24 + 16, "passphrase": 2 + 24 + 16 + 16}


def rounded(size, block):
    return ((size + block - 1) // block) * block


def compact_frame(size, block):
    # Exact-length AEAD plaintext is the body packet. Padded frames need an encrypted u16 length.
    return size if block == 1 else rounded(2 + size, block)


def original_bucket_frame(packet_size):
    return rounded(36 + packet_size, 64) - 36 + 2


@dataclass(frozen=True)
class Body:
    raw: bytes
    candidates: tuple
    wrapped: bytes

    def select(self, cost):
        return min(self.candidates, key=lambda packet: (cost(len(packet)), packet[0]))


def measure_bodies():
    sender = load_model(MODEL.read_bytes())
    receiver = load_model(MODEL.read_bytes())
    bodies = []
    for group in samples().values():
        for raw in group:
            packets = word_packets(raw, *sender)
            stream = short.encode(raw, sender[0], sender[1][7].tables)
            packets.append(bytes([short.MODE]) + stream)
            if any(short.open_packet(packet, *receiver) != raw for packet in packets):
                raise ValueError("public body failed independent recovery")
            wrapped = short.select(raw, *sender, wrapped_size)
            body = Body(raw, tuple(packets), wrapped)
            if body.select(wrapped_size) != wrapped:
                raise ValueError("wrapped baseline differs from metrical study")
            bodies.append(body)
    return bodies


def check_sizes():
    digest = bytes(range(32))
    for size in (1, 28, 29, 64, 92, 93, 2048):
        packet = bytes(size)
        wire = crypt("seal", digest, packet, KEY)
        if (len(wire) != 44 + 128 + 32 + rounded(36 + size, 64) or
                len(wire) != wrapped_size(size) or crypt("open", digest, wire, KEY) != packet):
            raise ValueError("wrapped size disagrees with authenticated host reference")
    for block in (8, 16, 64):
        for size in range(1, 2049):
            used = compact_frame(size, block)
            if used % block or not 0 <= used - (2 + size) < block:
                raise ValueError("compact length or padding boundary")


def summarize(name, sizes, stanzas):
    stanzas = sorted(stanzas)
    ranked = sorted(sizes)
    p95 = ceil(.95 * len(stanzas)) - 1
    visible = [visible_bytes(7, 4 * n) for n in stanzas]
    print(f"{name}: wire min/median/P95/max {ranked[0]}/{median(ranked):g}/{ranked[p95]}/{ranked[-1]}, "
          f"distinct public lengths {len(set(ranked))}; stanzas min/median/P95/max "
          f"{stanzas[0]}/{median(stanzas):g}/{stanzas[p95]}/{stanzas[-1]}, "
          f"UTF-8 median/P95 {median(visible):g}/{visible[p95]}, <=12 stanzas {sum(n <= 12 for n in stanzas)}, "
          f"60..80 B {sum(60 <= n <= 80 for n in sizes)}")


def check_compact(bodies, suite, route, receiver):
    binary = ROOT / "tools/stego-vectors/target/release" / ("compact-verse-fixture" + BIN)
    if not binary.is_file():
        raise FileNotFoundError("build the release compact-verse-fixture host binary")
    key = KEY if suite == "shared" else b"public host fixture only".ljust(32, b"!")
    digest = profile(hash_parts(route.banks.profile_parts()), route.choices)
    rx_digest = profile(hash_parts(receiver.banks.profile_parts()), receiver.choices)
    model = load_model(MODEL.read_bytes())

    def seal(packet):
        return helper([binary, "seal", suite], key + digest + packet)

    def open_wire(wire, credential=key, binding=rx_digest):
        return helper([binary, "open", suite], credential + binding + wire)

    for size in (1, 28, 29, 92, 93, 2048):
        packet = bytes(size)
        wire = seal(packet)
        if (len(wire) != CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(size) or
                open_wire(wire) != packet):
            raise ValueError("compact authenticated size boundary")
    for size in (0, 2049):
        expect_rejection(lambda: seal(bytes(size)))

    stanzas, sizes = [], []
    for i, body in enumerate(bodies):
        wire = seal(body.wrapped)
        text = route.render(wire)
        extracted = receiver.recover(text)
        packet = open_wire(extracted)
        if (extracted != wire or packet != body.wrapped or short.open_packet(packet, *model) != body.raw or
                len(wire) != CREDENTIAL_OVERHEAD[suite] + original_bucket_frame(len(packet))):
            raise ValueError("compact authenticated verse mismatch")
        if i == 0:
            if wire == seal(packet):
                raise ValueError("repeated compact fixture")
            expect_rejection(lambda: open_wire(wire, credential=key[::-1]))
            expect_rejection(lambda: open_wire(wire, binding=rx_digest[::-1]))
            expect_rejection(lambda: open_wire(wire[:-1]))
            expect_rejection(lambda: open_wire(wire + bytes(64)))
            for offset in (0, 1, 2, CREDENTIAL_OVERHEAD[suite] - 17,
                           CREDENTIAL_OVERHEAD[suite] - 16, -1):
                changed = bytearray(wire)
                changed[offset] ^= 1
                expect_rejection(lambda: open_wire(receiver.recover(route.render(bytes(changed)))))
        stanzas.append(text.count("\n") + 1)
        sizes.append(len(wire))
    summarize(f"authenticated {suite}/same-wrapped-classes/{len(bodies)} exact", sizes, stanzas)


def main():
    check_sizes()
    bodies = measure_bodies()
    banks, rx_banks = (VerseBanks(source_lines()) for _ in range(2))
    routes = {k: (MetricalVerse(banks, k), MetricalVerse(rx_banks, k)) for k in (8, 16, 64)}

    @lru_cache(maxsize=4096)
    def render(choices, index, size):
        # Use the same public transport control as the prior study, including leading zero bytes.
        packet = shake_256(b"metrical-calibration/v1/" + index.to_bytes(2, "big")).digest(size)
        route, receiver = routes[choices]
        text = route.render(packet)
        n = text.count("\n") + 1
        if (len(text.encode()) != visible_bytes(7, 4 * n) or len(text) != 33 * n - 1 or
                receiver.recover(text) != packet):
            raise ValueError("projected carrier length or round trip mismatch")
        return n

    def report(name, choices, sizes):
        measured = [render(choices, i, size) for i, size in enumerate(sizes)]
        summarize(name, sizes, measured)

    sizes = [wrapped_size(len(b.wrapped)) for b in bodies]
    report("wrapped-64/best64", 64, sizes)
    android_sizes = [min(wrapped_size(len(p)) for p in b.candidates if p[0] != short.MODE) for b in bodies]
    print("Existing Android body modes in the wrapped envelope:", dict(sorted(Counter(android_sizes).items())))
    for credential, overhead in CREDENTIAL_OVERHEAD.items():
        # Keep the exact previous packet-size classes (<=28, <=92, ...).
        # Reclaim the old u32 length and binding digest; put a u16 packet length in the encrypted frame.
        shifted = [overhead + original_bucket_frame(len(b.wrapped)) for b in bodies]
        report(f"{credential}/same-wrapped-classes/best64", 64, shifted)
    for block in (1, 8, 16, 64):
        packets = [b.select(lambda n: compact_frame(n, block)) for b in bodies]
        frames = [compact_frame(len(p), block) for p in packets]
        print(f"block {block}, body modes {dict(sorted(Counter(p[0] for p in packets).items()))}")
        for credential, overhead in CREDENTIAL_OVERHEAD.items():
            sizes = [overhead + n for n in frames]
            report(f"{credential}/block{block}/best64", 64, sizes)
            if block == 16:
                for choices in (8, 16):
                    report(f"{credential}/block16/best{choices}", choices, sizes)
                print("  wire medians for 12/15/16 Han", [
                    median(n for n, body in zip(sizes, bodies, strict=True) if len(body.raw) == 3 * length)
                    for length in (12, 15, 16)])
        if block == 16:
            # Optimistic steady-state lower bound. No handshake, counter or recovery fields are priced.
            report("session lower-bound/block16/best64", 64, [16 + n for n in frames])
        if block in (8, 16):
            # Isolate padding alone while retaining every current wrapped field and tag.
            def wrapped_with_block(n):
                return 204 + rounded(36 + n, block)
            report(f"wrapped/block{block}/best64", 64,
                   [wrapped_with_block(len(b.select(wrapped_with_block))) for b in bodies])
    print("Maximum whole envelope bytes guaranteed in twelve stanzas:",
          {k: ((tx.radix**12).bit_length()-2)//8 for k, (tx, _) in routes.items()})
    print("All projected sizes used real compressed packets. Each rendered transport fixture recovered.")
    for suite in CREDENTIAL_OVERHEAD:
        check_compact(bodies, suite, *routes[64])


if __name__ == "__main__":
    main()
