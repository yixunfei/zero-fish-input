"""Host-only four-line verse rank over the tone-marked, locked Wanxiang shici table."""
from bisect import bisect_right
from collections import Counter, defaultdict
from functools import lru_cache
from hashlib import file_digest
from io import TextIOWrapper
from itertools import accumulate
import json
from math import prod
from unicodedata import normalize
from zipfile import ZipFile

from p2_theme_pools import FAMILY_INDEX
from prose_ngram import CARRIER_BYTES, MAX_ENVELOPE_BYTES, CapacityError
from verse import LOCK, ROOT
from verse_scene_probe import layout, parse, unpack, visible_bytes


# P/Z denotes modern Mandarin level/oblique tone. Fixed endings are conservative.
PATTERNS = ("ZZPPZZP", "PPZZZPP", "PPZZPPZ", "ZZPPPZZ")
FORMS = ((1, 0, 3, 1), (2, 0, 3, 1), (0, 1, 2, 0), (3, 1, 2, 0))
RHYMES = ("ang", "ao", "ong", "ou")
TONE_MARKS = {"\u0304": "P", "\u0301": "P", "\u030c": "Z", "\u0300": "Z"}
ARCHIVE_SHA = "97c2e440302320e2d35fec56427ac9029c84f841a0df7c3d89b18b02efd11ab3"
REVISION = "26a9efeb18e604c091f4d3890d00bec723fe755f"
MAX_STANZAS = (CARRIER_BYTES + 1) // (visible_bytes(7, 4) + 1)


@lru_cache(maxsize=4096)
def reading(syllable):
    chars = normalize("NFD", syllable)
    tones = [TONE_MARKS[c] for c in chars if c in TONE_MARKS]
    plain = "".join(c for c in chars if "a" <= c <= "z")
    rhyme = next((ending for ending in RHYMES if plain.endswith(ending)), None)
    return (tones[0] if len(tones) == 1 else "?", rhyme)


def source_lines():
    lock = json.loads(LOCK.read_bytes())
    archive = ROOT / "build/dictionary-sources" / (REVISION + ".zip")
    with archive.open("rb") as raw:
        if (lock["revision"] != REVISION or lock["archive"]["sha256"] != ARCHIVE_SHA or
                file_digest(raw, "sha256").hexdigest() != ARCHIVE_SHA):
            raise ValueError("unexpected tone-marked dictionary archive")
    lines = {}
    with ZipFile(archive) as bundle:
        entry = bundle.getinfo(f"rime-wanxiang-{REVISION}/dicts/shici.dict.yaml")
        if entry.file_size > 32_000_000:
            raise ValueError("oversize tone-marked poetry table")
        with bundle.open(entry) as data, TextIOWrapper(data, encoding="utf-8") as rows:
            if not any(row.strip() == "..." for row in rows):
                raise ValueError("missing poetry data section")
            for row in rows:
                fields = row.rstrip().split("\t")
                line = fields[0]
                if len(fields) < 2 or len(line) != 7 or not all("一" <= c <= "鿿" for c in line):
                    continue
                syllables = fields[1].split()
                if len(syllables) != 7:
                    continue
                # A surface with conflicting whole-line pronunciations has no code.
                if lines.setdefault(line, syllables) != syllables:
                    lines[line] = None
    return {line: sounds for line, sounds in lines.items() if sounds is not None}


def line_type(tones):
    if "?" in tones:
        return None
    for i, pattern in enumerate(PATTERNS):
        # In ZZPPZZP keep the third syllable level to avoid an isolated level tone.
        if (tones[1] == pattern[1] and tones[3:] == pattern[3:] and
                (i != 0 or tones[2] == "P")):
            return i
    return None


class VerseBanks:
    def __init__(self, source):
        self.tags, self.images, self.fluency = {}, {}, {}
        bank = defaultdict(list)
        left, middle, first_pair, second_pair = (Counter() for _ in range(4))
        for line in sorted(source):
            first, mid, last = line[:2], line[2:4], line[4:]
            left[first] += 1
            middle[mid] += 1
            first_pair[first, mid] += 1
            second_pair[mid, last] += 1
            sounds = [reading(syllable) for syllable in source[line]]
            kind = line_type("".join(tone for tone, _ in sounds))
            if kind is None:
                continue
            rhyme = sounds[-1][1] if kind in (0, 1) else None
            if kind in (0, 1) and rhyme is None:
                continue
            self.tags[line] = (kind, rhyme)
            bank[kind, rhyme].append(line)
            families = {FAMILY_INDEX[c] for c in line if c in FAMILY_INDEX}
            self.images[line] = sum(1 << family for family in families)
        for line in self.tags:
            first, mid, last = line[:2], line[2:4], line[4:]
            # Fixed-point approximation of P(mid | first) * P(last | mid).
            self.fluency[line] = ((first_pair[first, mid] * second_pair[mid, last] << 24)
                                  // (left[first] * middle[mid]))
        self.positions = {line: i for lines in bank.values() for i, line in enumerate(lines)}
        self.groups = {}
        for form in FORMS:
            for rhyme in RHYMES:
                rows = tuple(bank[kind, rhyme if kind in (0, 1) else None] for kind in form)
                if all(rows):
                    self.groups[form, rhyme] = rows
        self.keys = tuple(self.groups)
        self.offsets = tuple(accumulate((prod(map(len, rows)) for rows in self.groups.values()), initial=0))
        self.starts = dict(zip(self.keys, self.offsets[:-1], strict=True))

    def stanza(self, rank):
        group = bisect_right(self.offsets, rank) - 1
        rank -= self.offsets[group]
        lines = []
        for row in self.groups[self.keys[group]]:
            rank, index = divmod(rank, len(row))
            lines.append(row[index])
        return lines

    def rank(self, lines):
        try:
            tags = [self.tags[line] for line in lines]
            form = tuple(kind for kind, _ in tags)
            rhyme = tags[1][1]
            rows = self.groups[form, rhyme]
            if any(group is not None and group != rhyme for _, group in tags):
                raise ValueError("inconsistent stanza rhyme")
            rank = 0
            for row, line in reversed(list(zip(rows, lines, strict=True))):
                rank = rank * len(row) + self.positions[line]
            return self.starts[form, rhyme] + rank
        except KeyError:
            raise ValueError("unknown line or metrical form") from None

    def score(self, lines):
        images = [self.images[line] for line in lines]
        links = sum(bool(a & b) for a, b in zip(images, images[1:]))
        endings = [line[-1] for line in lines if self.tags[line][1] is not None]
        # Avoid repeating a line or rhyme word before optimizing scene and phrase fit.
        return (len(set(lines)), len(set(endings)) - len(endings), links, sum(self.fluency[line] for line in lines))

    def profile_parts(self):
        yield ARCHIVE_SHA
        for (form, rhyme), rows in self.groups.items():
            yield bytes(form)
            yield rhyme
            for row in rows:
                yield len(row).to_bytes(4, "big")
                for line in row:
                    yield line.encode() + bytes([self.images[line]]) + self.fluency[line].to_bytes(4, "big")


class MetricalVerse:
    def __init__(self, banks, choices):
        if choices not in (1, 4, 8, 16, 64):
            raise ValueError("unknown stanza selection budget")
        self.banks, self.choices = banks, choices
        self.radix = banks.offsets[-1] // choices
        if self.radix < 2:
            raise ValueError("insufficient metrical choices")

    def best(self, digit):
        # Each digit has disjoint alternatives. The public score and tie order
        # select exactly one canonical spelling without touching encryption randomness.
        if self.choices == 1:
            return self.banks.stanza(digit)
        candidates = (self.banks.stanza(digit + k * self.radix) for k in range(self.choices))
        return max(candidates, key=self.banks.score)

    def render(self, packet):
        if not 1 <= len(packet) <= MAX_ENVELOPE_BYTES:
            raise CapacityError("envelope size")
        value = int.from_bytes(b"\x01" + packet, "big")
        lines = []
        while value:
            if len(lines) == 4 * MAX_STANZAS:
                raise CapacityError("metrical verse exceeds the carrier limit")
            value, digit = divmod(value, self.radix)
            lines.extend(self.best(digit))
        return layout(lines)

    def recover(self, surface):
        lines = parse(surface, 7)
        if len(lines) % 4:
            raise ValueError("incomplete stanza")
        value = 0
        for at in reversed(range(0, len(lines), 4)):
            rank = self.banks.rank(lines[at:at + 4])
            if rank >= self.choices * self.radix:
                raise ValueError("unused stanza rank")
            value = value * self.radix + rank % self.radix
        packet = unpack(value)
        if self.render(packet) != surface:
            raise ValueError("noncanonical stanza")
        return packet
