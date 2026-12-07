"""Measure short bodies, authenticated verse round trips and the cost of stanza selection."""
from collections import Counter, defaultdict
from hashlib import sha256, shake_256
from math import ceil, log2
from pathlib import Path
from statistics import median
import sys
from time import perf_counter

sys.path.insert(0, str(Path(__file__).resolve().parent))
import short_range_body as short
from association_probe import envelope_bytes
from metrical_verse import MAX_STANZAS, MetricalVerse, VerseBanks, reading, source_lines
from p2_theme_pools import FAMILY_INDEX, last_image
from prose_corpus_coverage_probe import read_source
from prose_grammar_probe import expect_rejection
from scene_roundtrip import KEY, MODEL, MODEL_SHA, crypt, hash_parts
from scene_word_model import decode_body, encode_body, load_model
from verse import ROOT, Resources
from verse_scene_probe import FrozenVerse, fixed_bound, layout, parse


def samples():
    source = ROOT / "build/model-evaluation/corpus-coverage-sources/cmn_sentences_detailed.tsv.bz2"
    groups = defaultdict(set)
    for row in read_source(source):
        text = row.text.removesuffix("。")
        if len(text) in (12, 15, 16) and all("一" <= c <= "鿿" for c in text):
            groups[len(text)].add(text.encode())
    if any(len(groups[n]) < 64 for n in (12, 15, 16)):
        raise ValueError("incomplete short-message sample")
    return {size: sorted(groups[size], key=lambda raw: sha256(raw).digest())[:64] for size in (12, 15, 16)}


def wrapped_size(packet_size):
    # envelope_bytes() charges the original three-byte packet header itself.
    return envelope_bytes(packet_size - 3)


def report_bodies(groups, sender, receiver):
    chosen = []
    for size, messages in groups.items():
        changes, buckets = Counter(), Counter()
        rates, baseline_rates, bigram_rates = [], [], []
        for raw in messages:
            word, codecs = sender
            base = encode_body(raw, word, codecs)
            body = short.select(raw, word, codecs, wrapped_size)
            stream = short.encode(raw, word, codecs[7].tables)
            bigram = codecs[7].encode(word.tokenize(raw))[0]
            if (short.open_packet(body, *receiver) != raw or decode_body(base, *receiver) != raw
                    or short.decode(stream, receiver[0], receiver[1][7].tables) != raw
                    or receiver[1][7].decode(bigram, len(raw)) != raw):
                raise ValueError("public short body mismatch")
            baseline_rates.append(8 * (len(base) - 3) / size)
            bigram_rates.append(8 * len(bigram) / size)
            rates.append(8 * len(stream) / size)
            changes[wrapped_size(len(base)) - wrapped_size(len(body))] += 1
            buckets[wrapped_size(len(body))] += 1
            chosen.append((raw, body))
        print(f"{size} Han / {len(messages)}: median bits/Han current/bigram/EOF "
              f"{median(baseline_rates):.2f}/{median(bigram_rates):.2f}/{median(rates):.2f}; "
              f"EOF range {min(rates):.2f}..{max(rates):.2f}, <=8 {sum(r <= 8 for r in rates)}; "
              f"wrapped savings(B) {dict(sorted(changes.items()))}; sizes {dict(sorted(buckets.items()))}")
    return chosen


def frozen_stanzas(route):
    # Count paths by the only state used by the existing Android classifier.
    def counts(lines):
        return Counter(FAMILY_INDEX[last_image(line)] for line in lines)
    states = counts(route.opening)
    transitions = [counts(lines) for lines in route.pools.groups]
    for _ in range(3):
        states = {end: sum(states[start] * row[end] for start, row in enumerate(transitions)) for end in states}
    return sum(states.values())


def count_chunk_choices(lines):
    # Each valid 2+2+3 spelling has exactly one middle chunk.
    starts, ends = defaultdict(set), defaultdict(set)
    for line in lines:
        starts[line[2:4]].add(line[:2])
        ends[line[2:4]].add(line[4:])
    return sum(len(left) * len(ends[mid]) for mid, left in starts.items())


def profile(banks_digest, choices):
    return hash_parts(("host/metrical-verse/v1/short-eof-31/v1", bytes.fromhex(MODEL_SHA), banks_digest,
                       bytes([choices])))


def metrics(texts, level_rhymes):
    lengths, links, matched_rhymes, different_ends, stanzas = [], 0, 0, 0, 0
    for text in texts:
        lengths.append(len(text.encode()))
        lines = parse(text, 7)
        for at in range(0, len(lines) - 3, 4):
            stanza = lines[at:at + 4]
            images = [set(FAMILY_INDEX[c] for c in line if c in FAMILY_INDEX) for line in stanza]
            links += sum(not a.isdisjoint(b) for a, b in zip(images, images[1:]))
            second, fourth = (level_rhymes.get(stanza[i]) for i in (1, 3))
            matched_rhymes += second is not None and second == fourth
            different_ends += stanza[1][-1] != stanza[3][-1]
            stanzas += 1
    return (f"median/max UTF-8 {median(lengths):g}/{max(lengths)}, adjacent family {links/(3*stanzas):.1%}, "
            f"selected rhyme match {matched_rhymes/stanzas:.1%}, distinct even endings {different_ends/stanzas:.1%}")


def check_route(route, other, chosen, digest, decoder):
    for size in (1, 6, 7, 16, 268):
        for fill in (0, 255):
            packet = bytes([fill]) * size
            if other.recover(route.render(packet)) != packet:
                raise ValueError("boundary value lost")
    maximum = fixed_bound(route.radix ** MAX_STANZAS - 1)
    for size in (maximum, maximum + 1):
        packet = bytes([255]) * size
        if int.from_bytes(b"\x01" + packet, "big") < route.radix ** MAX_STANZAS:
            if other.recover(route.render(packet)) != packet:
                raise ValueError("carrier limit mismatch")
        else:
            expect_rejection(lambda: route.render(packet))
    raw, body = chosen
    envelope = crypt("seal", digest, body)
    text = route.render(envelope)
    recovered = other.recover(text)
    if (len(envelope) != wrapped_size(len(body)) or recovered != envelope or
            short.open_packet(crypt("open", digest, recovered), *decoder) != raw):
        raise ValueError("authenticated recovery mismatch")
    expect_rejection(lambda: crypt("open", digest, recovered, bytes(reversed(KEY))))
    expect_rejection(lambda: crypt("open", bytes(reversed(digest)), recovered))
    modified = envelope[:-1] + bytes([envelope[-1] ^ 1])
    expect_rejection(lambda: crypt("open", digest, other.recover(route.render(modified))))
    for damaged in (text[:-1], text + "\n", layout(parse(text, 7)[:-1]), "甲" * 16385):
        expect_rejection(lambda: other.recover(damaged))
    if route.choices > 1:
        lines = parse(text, 7)
        rank = route.banks.rank(lines[:4])
        alternative = (rank + route.radix) % (route.radix * route.choices)
        expect_rejection(lambda: other.recover(layout(route.banks.stanza(alternative) + lines[4:])))


def controls(sender, decoder):
    word, codecs = sender
    fixture = "山雨𠀋🙂".encode()
    vector = bytes.fromhex("5f3fc32b1a1b585307f336c329ac")
    if (short.encode(fixture, word, codecs[7].tables) != vector or
            short.decode(vector, word, codecs[7].tables) != fixture):
        raise ValueError("short arithmetic vector mismatch")
    for raw in (b"x", b"a" * 64, bytes(range(64)), "繁體𠀋🙂e\u0301\r\n".encode()):
        stream = short.encode(raw, word, codecs[7].tables)
        if short.decode(stream, decoder[0], decoder[1][7].tables) != raw:
            raise ValueError("short body control mismatch")
        expect_rejection(lambda: short.decode(stream + b"\0", word, codecs[7].tables))
    for invalid in (b"", b"\xff", b"x" * 65):
        expect_rejection(lambda: short.encode(invalid, word, codecs[7].tables))
    for invalid in (b"", b"\xff", bytes(128), bytes(129)):
        expect_rejection(lambda: short.decode(invalid, word, codecs[7].tables))
    for raw in (b"a" * 65, "的".encode() * 682 + b"ab"):
        if short.select(raw, *sender, wrapped_size) != encode_body(raw, *sender):
            raise ValueError("long body fallback mismatch")
    expect_rejection(lambda: short.select(b"x" * 2048, *sender, wrapped_size))


def check_stanza_ranks(banks):
    for key, start, end in zip(banks.keys, banks.offsets[:-1], banks.offsets[1:], strict=True):
        for rank in (start, (start + end) // 2, end - 1):
            if banks.rank(banks.stanza(rank)) != rank:
                raise ValueError("form/rhyme boundary lost")
        lines = banks.stanza(start)
        form, rhyme = key
        other = next(rows for (k, r), rows in banks.groups.items() if k == form and r != rhyme)
        lines[-1] = other[-1][0]
        expect_rejection(lambda: banks.rank(lines))


def check_authenticated(route, rx, digest, bodies, decoder):
    for raw, body in bodies:
        envelope = crypt("seal", digest, body)
        recovered = rx.recover(route.render(envelope))
        if (len(envelope) != wrapped_size(len(body)) or recovered != envelope or
                short.open_packet(crypt("open", digest, recovered), *decoder) != raw):
            raise ValueError("authenticated short message mismatch")
    print(f"best of {route.choices}: {len(bodies)} fresh authenticated public messages recovered")


def main():
    sender, decoder = (load_model(MODEL.read_bytes()) for _ in range(2))
    controls(sender, decoder)
    bodies = report_bodies(samples(), sender, decoder)
    source = source_lines()
    level_rhymes = {}
    for line, syllables in source.items():
        tone, rhyme = reading(syllables[-1])
        if tone == "P":
            level_rhymes[line] = rhyme
    frozen = FrozenVerse(7, sorted(source))
    banks = VerseBanks(source)
    other = VerseBanks(source_lines())
    check_stanza_ranks(banks)
    family_hash = hash_parts(banks.profile_parts())
    if (family_hash.hex() != "f9ff0b2e3ebfc8c6620fdda6f6a23acaf7516d659c46b7c888326ff1b5a10694" or
            hash_parts(other.profile_parts()) != family_hash):
        raise ValueError("rank or score differs between endpoints")
    count = frozen_stanzas(frozen)
    joined = count_chunk_choices(source)
    print(f"2+2+3 attested joins before meter {joined} lines ({4*log2(joined):.3f} bits/four lines)")
    print(f"frozen {count} four-line paths ({log2(count):.3f} bits); "
          f"regulated {len(banks.tags)} lines, {len(banks.groups)} groups, {banks.offsets[-1]} paths")
    # All routes get the exact same public, reproducible transport bytes.
    packets = [shake_256(b"metrical-calibration/v1/" + i.to_bytes(2, "big")).digest(wrapped_size(len(body)))
               for i, (_, body) in enumerate(bodies)]
    frozen_rx = FrozenVerse(7, Resources().seven)
    baseline = [frozen.render(p) for p in packets]
    if any(frozen_rx.recover(text) != p for text, p in zip(baseline, packets, strict=True)):
        raise ValueError("frozen control recovery mismatch")
    print("frozen", metrics(baseline, level_rhymes), f"{len(packets)} exact")
    for choices in (1, 4, 8, 16, 64):
        route, rx = (MetricalVerse(b, choices) for b in (banks, other))
        digest = profile(family_hash, choices)
        if choices == 64:
            if sha256(route.render(bytes(range(32))).encode()).hexdigest() != (
                    "31db18830bf23134a60c783b6f7540993a42d0463b4755747276228a10e0a5c3"):
                raise ValueError("canonical metrical verse vector mismatch")
            check_authenticated(route, rx, digest, bodies, decoder)
        for mode in sorted({p[0] for _, p in bodies}):
            check_route(route, rx, next(pair for pair in bodies if pair[1][0] == mode), digest, decoder)
        texts, times = [], []
        for packet in packets:
            start = perf_counter()
            text = route.render(packet)
            times.append(1000 * (perf_counter() - start))
            if rx.recover(text) != packet:
                raise ValueError("paired surface mismatch")
            texts.append(text)
        print(f"best of {choices}: {log2(route.radix):.3f} bits/stanza, "
              f"{metrics(texts, level_rhymes)}, {len(texts)} exact, host surface ms median/P95 "
              f"{median(times):.2f}/{sorted(times)[ceil(.95 * len(times)) - 1]:.2f}")
    print("Authenticated endpoints, alternate spellings, capacity boundaries and malformed controls passed.")


if __name__ == "__main__":
    main()
