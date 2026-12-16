"""Losslessly package reviewed tables; original bytes/hashes remain the runtime contract."""
from collections import Counter, defaultdict
import struct
import hashlib
import json
import lzma
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'engine-rime/build/generated/publicDictionaryAssets/rime'
TARGET = ROOT / 'engine-rime/build/generated/compressedDictionaryAssets/rime'


# These phrase tables shrink after XZ. For zi and the three small tables
# (cuoyin, fangyan, taifeng), the reading map costs more than it saves.
READING_TABLES = {f'dicts/{table}.dict.yaml' for table in (
    'jichu', 'shici', 'lianxiang', 'diming', 'wuzhong', 'mingren',
    'yixue', 'huaxue', 'renming', 'yaopin', 'duoyin', 'yiren',
)}


def predictable_row(line):
    fields = line.split(b'\t')
    if len(fields) != 3 or not fields[2].isdigit():
        return None
    word = fields[0].decode('utf-8')
    readings = fields[1].split(b' ')
    if not word or len(word) != len(readings) or not all(0x800 <= ord(c) <= 0xffff for c in word):
        return None
    if not all(0 < len(r) <= 31 for r in readings):
        return None
    return word, readings, fields[2]


def pack_readings(source):
    # Keep every exception verbatim. All row order, weights and spellings are contractual.
    lines = source.split(b'\n')
    if lines.pop() != b'' or any(len(line) > 8190 for line in lines):
        raise ValueError('Unsupported public table layout')
    frequencies = defaultdict(Counter)
    for line in lines:
        row = predictable_row(line)
        if row:
            for char, reading in zip(row[0], row[1]):
                frequencies[char][reading] += 1
    mapping = {char: counts.most_common(1)[0][0] for char, counts in frequencies.items()}
    result = bytearray(struct.pack('>H', len(mapping)))
    for char, reading in sorted(mapping.items()):
        result.extend(struct.pack('>HB', ord(char), len(reading)) + reading)
    for line in lines:
        row = predictable_row(line)
        if row and all(mapping[c] == r for c, r in zip(row[0], row[1])):
            result.extend(row[0].encode() + b'\t' + row[2])
        else:
            result.extend(b'\0' + line)
        result.append(10)
    return result


def prepare():
    metadata = json.loads((SOURCE / 'public-dictionaries.json').read_text(encoding='utf-8'))
    records = {}
    (TARGET / 'dicts').mkdir(parents=True, exist_ok=True)
    for name, checksum in sorted(metadata['files'].items()):
        if not name.startswith('dicts/'):
            continue
        source = (SOURCE / name).read_bytes()
        if hashlib.sha256(source).hexdigest() != checksum:
            raise ValueError('Unverified dictionary')
        encoding = "reading-map-v1" if name in READING_TABLES else "raw"
        payload = pack_readings(source) if name in READING_TABLES else source
        data = lzma.compress(payload, format=lzma.FORMAT_XZ, check=lzma.CHECK_CRC64, preset=6)
        (TARGET / (name + '.xz')).write_bytes(data)
        records[name] = {'encoding': encoding, 'bytes': len(source), 'sha256': checksum,
                         'archiveBytes': len(data), 'archiveSha256': hashlib.sha256(data).hexdigest()}
    if len(records) != 16:
        raise ValueError('Incomplete core tables')
    (TARGET / 'dictionary-archives.json').write_text(
        json.dumps({'format': 1, 'files': records}, indent=2) + '\n', encoding='utf-8', newline='\n')


if __name__ == '__main__':
    prepare()
