"""Check full/lite APK contents and reject incremental ZIP space left behind."""
import argparse
import json
from pathlib import Path
import zipfile
import hashlib
import lzma
import io
import struct

ROOT = Path(__file__).resolve().parents[2]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def verify_prebuilt(archive, names):
    root = ROOT / 'engine-rime/prebuilt/rime/prebuilt'
    manifest = (root / 'manifest.json').read_bytes()
    metadata = json.loads(manifest)
    expected = {'zeroinput_public.table.bin.xz', 'zeroinput_public.reverse.bin.xz',
                'zeroinput_pinyin.prism.bin.xz'}
    require(set(metadata['files']) == expected, 'Unexpected reviewed prebuilt file set')
    prefix = 'assets/rime/prebuilt/'
    require({name for name in names if name.startswith(prefix)} ==
            {prefix + name for name in expected | {'manifest.json'}}, 'Incomplete prebuilt startup assets')
    require(archive.read(prefix + 'manifest.json') == manifest, 'Unreviewed prebuilt manifest')
    for name in expected:
        record = metadata['files'][name]
        entry = archive.getinfo(prefix + name)
        require(entry.compress_type == zipfile.ZIP_STORED, 'Prebuilt XZ was double-compressed')
        require(entry.file_size == record['archiveBytes'] and
                hashlib.sha256(archive.read(entry)).hexdigest() == record['archiveSha256'],
                'Damaged prebuilt startup asset')


LOCAL_RUNTIME = 'libzeroinput_local_inference.so'
REQUIRED_LIBRARIES = {'libzeroinput_rime.so', 'libc++_shared.so',
                      'libonnxruntime.so', 'libonnxruntime4j_jni.so', LOCAL_RUNTIME}
# ELF class and machine for each Android target.
ELF_TARGETS = {'arm64-v8a': (2, 183), 'armeabi-v7a': (1, 40), 'x86_64': (2, 62)}
SUPPORTED_ABIS = set(ELF_TARGETS)
LOCAL_JNI = {b'Java_dev_zeroinput_ime_localmodel_' + method for method in (
    b'LlamaTextRuntime_nativeCreate', b'LlamaTextRuntime_nativeLoad',
    b'LlamaTextRuntime_nativeGenerate', b'LlamaTextRuntime_nativeCancel',
    b'LlamaTextRuntime_nativeClose', b'SenseVoiceFeatures_nativeExtract',
    b'SenseVoiceFeatures_nativeWithScores',
)}


def verify_local_runtime(data, abi):
    """Check defined JNI exports in the stripped library, including the absence of timing hooks."""
    width, machine = ELF_TARGETS[abi]
    wide = width == 2
    require(len(data) >= 64 and data[:7] == b'\x7fELF' + bytes((width, 1, 1)) and
            struct.unpack_from('<HH', data, 16) == (3, machine), 'Incorrect local runtime ABI')
    offset, = struct.unpack_from('<Q' if wide else '<I', data, 40 if wide else 32)
    stride, count = struct.unpack_from('<HH', data, 58 if wide else 46)
    section = struct.Struct('<IIQQQQIIQQ' if wide else '<IIIIIIIIII')
    require(stride == section.size and offset >= (64 if wide else 52) and offset + stride * count <= len(data),
            'Invalid local runtime section table')
    sections = [section.unpack_from(data, offset + stride * i) for i in range(count)]
    tables = [s for s in sections if s[1] == 11]  # SHT_DYNSYM
    require(len(tables) == 1, 'Missing or ambiguous local runtime symbol table')
    start, size, link = tables[0][4:7]
    symbol = struct.Struct('<IBBHQQ' if wide else '<IIIBBH')
    require(tables[0][9] == symbol.size and size % symbol.size == 0 and start + size <= len(data)
            and link < count and sections[link][1] == 3, 'Invalid local runtime symbol table')
    names, length = sections[link][4:6]
    require(names + length <= len(data), 'Truncated local runtime string table')
    exports = set()
    for pos in range(start, start + size, symbol.size):
        entry = symbol.unpack_from(data, pos)
        name = names + entry[0]
        info, visibility, index = entry[1:4] if wide else entry[3:6]
        if not 0 < index < count or (visibility & 3) not in (0, 3) or (info >> 4) not in (1, 2):
            continue
        if not data.startswith(b'Java_', name, names + length):
            continue
        end = data.find(b'\0', name, names + length)
        require(end >= 0 and (info & 15) == 2, 'Invalid JNI function in local runtime')
        exports.add(data[name:end])
    require(exports == LOCAL_JNI, 'Unexpected local runtime JNI exports for ' + abi)


def verify_native_libraries(names, expected_abis=None):
    libraries = {}
    for name in names:
        parts = name.split('/')
        if len(parts) == 3 and parts[0] == 'lib' and parts[2].endswith('.so'):
            libraries.setdefault(parts[1], set()).add(parts[2])
    expected = set(expected_abis) if expected_abis is not None else set(libraries)
    require(expected and expected <= SUPPORTED_ABIS and set(libraries) == expected,
            'Missing or unsupported native ABI')
    for abi in sorted(expected):
        require(REQUIRED_LIBRARIES <= libraries[abi],
                f'Missing required native libraries for {abi}: ' +
                ', '.join(sorted(REQUIRED_LIBRARIES - libraries[abi])))


def verify_same_payload(original, repacked):
    with zipfile.ZipFile(original) as before, zipfile.ZipFile(repacked) as after:
        names = before.namelist()
        require(len(set(names)) == len(names) and names == after.namelist(),
                'Recompression changed the APK entry list')
        for name in names:
            source, target = before.getinfo(name), after.getinfo(name)
            require((source.file_size, source.compress_type) == (target.file_size, target.compress_type),
                    f'Recompression changed the length or storage method of {name}')
            with before.open(source) as left, after.open(target) as right:
                require(hashlib.file_digest(left, 'sha256').digest() == hashlib.file_digest(right, 'sha256').digest(),
                        f'Recompression changed the contents of {name}')


def original_table(data, encoding, expected_size):
    if encoding == 'raw':
        return data
    require(encoding == 'reading-map-v1', 'Unknown table encoding')
    with io.BytesIO(data) as source:
        require(len(data) >= 2, 'Truncated reading map')
        count, = struct.unpack('>H', source.read(2))
        readings = {}
        for _ in range(count):
            header = source.read(3)
            require(len(header) == 3, 'Truncated reading map')
            code, length = struct.unpack('>HB', header)
            require(code >= 0x800 and not 0xd800 <= code <= 0xdfff and
                    chr(code) not in readings and 0 < length <= 31, 'Invalid reading map')
            reading = source.read(length)
            require(len(reading) == length, 'Truncated reading')
            readings[chr(code)] = reading
        result = bytearray()
        for row in iter(lambda: source.readline(8193), b''):
            require(len(row) <= 8192 and row.endswith(b'\n'), 'Invalid reading-map row')
            if row.startswith(b'\0'):
                restored = row[1:]
            else:
                word, separator, weight = row.partition(b'\t')
                characters = word.decode('utf-8')
                require(separator and characters and all(c in readings for c in characters), 'Invalid mapped word')
                restored = b'\t'.join([word, b' '.join(readings[c] for c in characters), weight])
            require(len(result) + len(restored) <= expected_size, 'Oversized core table')
            result.extend(restored)
        return result


def verify_tables(archive, names, lock):
    paths = {'dicts/' + table + '.dict.yaml' for table in lock['tables']}
    prefix = 'assets/rime/'
    require({n for n in names if n.startswith(prefix + 'dicts/')} ==
            {prefix + p + '.xz' for p in paths}, 'Incorrect core tables')
    def read_manifest(name):
        entry = archive.getinfo(prefix + name)
        require(entry.file_size <= 256 * 1024, 'Oversized dictionary manifest')
        return json.loads(archive.read(entry))

    sources = read_manifest('public-dictionaries.json')
    require(sources['files'] == lock['preparedFiles'] and sources['version'] == lock['version'] and
            sources['revision'] == lock['revision'], 'Unreviewed dictionary identity')
    definition = 'zeroinput_public.dict.yaml'
    with archive.open(prefix + definition) as contents:
        require(hashlib.file_digest(contents, 'sha256').hexdigest() == lock['preparedFiles'][definition],
                'Unverified dictionary definition')
    metadata = read_manifest('dictionary-archives.json')
    require(type(metadata['format']) is int and metadata['format'] == 1 and set(metadata['files']) == paths,
            'Incorrect dictionary archive manifest')
    for path in paths:
        spec = metadata['files'][path]
        entry = archive.getinfo(prefix + path + '.xz')
        require(entry.compress_type == zipfile.ZIP_STORED, 'XZ table was double-compressed')
        require(0 < entry.file_size == spec['archiveBytes'] <= 50_000_000, 'Incorrect archive length')
        size = spec['bytes']
        require(type(size) is int and 0 < size <= 100_000_000 and
                spec['sha256'] == lock['preparedFiles'][path], 'Unverified core table manifest')
        compressed = archive.read(entry)
        require(hashlib.sha256(compressed).hexdigest() == spec['archiveSha256'], 'Unverified core archive')
        decoder = lzma.LZMADecompressor(format=lzma.FORMAT_XZ, memlimit=16 * 1024 * 1024)
        # Each verbatim row can add one marker per original newline, plus the bounded map.
        limit = size if spec['encoding'] == 'raw' else 2 * size + 2 + 65535 * 34
        payload = decoder.decompress(compressed, max_length=limit + 1)
        require(len(payload) <= limit and decoder.eof and not decoder.unused_data, 'Invalid core XZ stream')
        restored = original_table(payload, spec['encoding'], size)
        require(len(restored) == size and hashlib.sha256(restored).hexdigest() == spec['sha256'],
                'Unverified core table')


def verify(path, bundle, expected_abis=None):
    lock = json.loads((ROOT / 'tools/dictionaries/sources.lock.json').read_text(encoding='utf-8'))
    catalog = json.loads((ROOT / 'tools/resources/catalog.json').read_text(encoding='utf-8'))
    runtime = json.loads((ROOT / 'tools/onnxruntime/runtime.lock.json').read_text())
    with zipfile.ZipFile(path) as archive:
        entries = archive.infolist()
        names = {entry.filename for entry in entries}
        require(len(names) == len(entries), 'Duplicate APK entries')
        verify_native_libraries(names, expected_abis)
        runtime_abis = {name.split('/')[1] for name in names if name.startswith('lib/') and name.endswith('/libonnxruntime.so')}
        jni_abis = {name.split('/')[1] for name in names if name.startswith('lib/') and name.endswith('/libonnxruntime4j_jni.so')}
        require(runtime_abis and runtime_abis == jni_abis and runtime_abis <= runtime['libraries'].keys(),
                'Missing or unsupported runtime ABI')
        for abi in runtime_abis:
            local = archive.getinfo(f'lib/{abi}/{LOCAL_RUNTIME}')
            require(0 < local.file_size <= 256 * 1024 * 1024, 'Invalid local runtime size')
            verify_local_runtime(archive.read(local), abi)
        verify_prebuilt(archive, names)
        verify_tables(archive, names, lock)
        for entry in entries:
            if entry.filename.startswith('lib/') and entry.filename.endswith('.so'):
                require(entry.compress_type == zipfile.ZIP_DEFLATED, 'Native library is not compressed')
                if entry.filename.endswith('/libonnxruntime.so'):
                    abi = entry.filename.split('/')[1]
                    require(hashlib.sha256(archive.read(entry)).hexdigest() == runtime['libraries'][abi], 'Unverified ONNX runtime')
                if entry.filename.endswith('/libonnxruntime4j_jni.so'):
                    abi = entry.filename.split('/')[1]
                    require(hashlib.sha256(archive.read(entry)).hexdigest() == runtime['jni'][abi], 'Unverified JNI binding')
        bundled_packs = {'mini-int8'} if bundle == 'full' else set()
        for pack in catalog['packs']:
            for spec in pack['files']:
                name = 'assets/' + spec['name']
                require((name in names) == (pack['id'] in bundled_packs), 'Incorrect optional resource contents')
                if pack['id'] in bundled_packs:
                    require(archive.getinfo(name).file_size == spec['bytes'] and
                            hashlib.sha256(archive.read(name)).hexdigest() == spec['sha256'], 'Unverified optional resource')
        require('assets/rime/luna_pinyin.dict.yaml' not in names and 'assets/rime/essay.txt' not in names,
                'Obsolete source dictionaries were packaged')
        require('assets/glide-zh.tsv' in names, 'Missing offline glide index')
        require(('assets/mini-int8/model.onnx' in names) == (bundle == 'full'), 'Incorrect full/lite model set')
        require(not any(name.lower().endswith(('.gguf', '.onnx')) and name != 'assets/mini-int8/model.onnx'
                        for name in names),
                'Optional local model weights must stay outside APKs')
        emoji_images = [name for name in names if name.startswith('assets/emoji/18.0/images/')]
        require(len(emoji_images) == 3972, 'Emoji artwork set is incomplete')
        payload = sum(entry.compress_size for entry in entries)
        require(path.stat().st_size - payload < 8 * 1024 * 1024, 'APK retains obsolete ZIP space; rebuild packaging')
    print(f'{bundle}: {path.name}: {path.stat().st_size} bytes; contents verified')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('bundle', choices=['full', 'lite'])
    parser.add_argument('apk', type=Path)
    parser.add_argument('--abis', nargs='+', choices=sorted(SUPPORTED_ABIS))
    parser.add_argument('--same-payload-as', type=Path, metavar='UNSIGNED_APK',
                        help='Check every repacked entry against the original unsigned build')
    args = parser.parse_args()
    if args.same_payload_as is not None:
        verify_same_payload(args.same_payload_as, args.apk)
    verify(args.apk, args.bundle, args.abis)
