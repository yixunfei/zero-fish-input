"""Offline negative tests for the APK supply-chain boundary."""
import hashlib
import importlib.util
import json
import lzma
from pathlib import Path
import struct
import tempfile
import subprocess
import sys
import unittest
import zipfile

SPEC = importlib.util.spec_from_file_location('verify_apk', Path(__file__).with_name('verify-apk.py'))
VERIFIER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(VERIFIER)


def local_library(abi='x86_64', *, extra=(), omit=None, visibility=0, defined=True):
    """Minimal stripped Android ELF with a dynamic symbol table and its string table."""
    width, machine = {'armeabi-v7a': (1, 40), 'arm64-v8a': (2, 183), 'x86_64': (2, 62)}[abi]
    wide = width == 2
    header_size, stride, symbol_size = (64, 64, 24) if wide else (52, 40, 16)
    header = bytearray(header_size)
    header[:7] = b'\x7fELF' + bytes((width, 1, 1))
    struct.pack_into('<HH', header, 16, 3, machine)
    struct.pack_into('<Q' if wide else '<I', header, 40 if wide else 32, header_size)
    struct.pack_into('<HHH', header, 58 if wide else 46, stride, 4, 0)
    names, symbols = bytearray(b'\0'), bytearray(symbol_size)
    for export in sorted(VERIFIER.LOCAL_JNI.union(extra)):
        offset = len(names)
        names.extend(export + b'\0')
        if export == omit:
            continue  # Keep the name in the file without actually exporting it.
        index = 3 if defined else 0
        symbols.extend(struct.pack('<IBBHQQ', offset, 0x12, visibility, index, 0, 1) if wide else
                       struct.pack('<IIIBBH', offset, 0, 1, 0x12, visibility, index))
    sections = bytearray(4 * stride)
    position = header_size + len(sections)
    for i, (kind, data, link, size) in enumerate(((11, symbols, 2, symbol_size), (3, names, 0, 0),
                                                  (1, b'\0', 0, 0)), 1):
        struct.pack_into('<IIQQQQIIQQ' if wide else '<IIIIIIIIII', sections, i * stride,
                         0, kind, 0, 0, position, len(data), link, 0, 1, size)
        position += len(data)
    return bytes(header + sections + symbols + names + b'\0')


class LocalInferenceLibraryTest(unittest.TestCase):
    def test_only_defined_visible_functions_count_for_each_target(self):
        for abi in VERIFIER.SUPPORTED_ABIS:
            VERIFIER.verify_local_runtime(local_library(abi), abi)
            for options in ({'visibility': 2}, {'defined': False}, *({'omit': name} for name in VERIFIER.LOCAL_JNI)):
                with self.subTest(abi=abi, options=options), self.assertRaisesRegex(ValueError, 'JNI exports'):
                    VERIFIER.verify_local_runtime(local_library(abi, **options), abi)

    def test_wrong_machine_and_truncated_symbol_data_fail(self):
        library = local_library('arm64-v8a')
        with self.assertRaisesRegex(ValueError, 'ABI'):
            VERIFIER.verify_local_runtime(library, 'x86_64')
        for cut in (0, 55, 68, 330, len(library) - 2):
            with self.subTest(cut=cut), self.assertRaises(ValueError):
                VERIFIER.verify_local_runtime(library[:cut], 'arm64-v8a')


class RecompressedPayloadTest(unittest.TestCase):
    def test_repacking_preserves_paths_storage_methods_and_uncompressed_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            original = Path(directory) / 'original.apk'
            repacked = Path(directory) / 'repacked.apk'
            with zipfile.ZipFile(original, 'w', zipfile.ZIP_DEFLATED, compresslevel=1) as archive:
                archive.writestr('assets/sample', b'abc' * 4096)
            for name, data, method, valid in [
                ('assets/sample', b'abc' * 4096, zipfile.ZIP_DEFLATED, True),
                ('assets/renamed', b'abc' * 4096, zipfile.ZIP_DEFLATED, False),
                ('assets/sample', b'acb' * 4096, zipfile.ZIP_DEFLATED, False),
                ('assets/sample', b'abc' * 4096, zipfile.ZIP_STORED, False),
            ]:
                with self.subTest(name=name, method=method, valid=valid):
                    with zipfile.ZipFile(repacked, 'w', method) as archive:
                        archive.writestr(name, data)
                    if valid:
                        VERIFIER.verify_same_payload(original, repacked)
                    else:
                        with self.assertRaises(ValueError):
                            VERIFIER.verify_same_payload(original, repacked)


class ReadingMapTest(unittest.TestCase):
    def test_restored_rows_preserve_literal_and_mapped_bytes_and_enforce_limits(self):
        definition = struct.pack('>HB', ord('你'), 2) + b'ni'
        header = struct.pack('>H', 1) + definition
        mapped = '你你\t5\n'.encode()
        original = '# public\n你你\tni ni\t5\n'.encode()
        data = header + b'\0# public\n' + mapped
        self.assertEqual(original, VERIFIER.original_table(data, 'reading-map-v1', len(original)))
        for malformed, limit in [(data, len(original) - 1), (data[:-1], len(original)),
                                 (struct.pack('>H', 2) + definition * 2 + mapped, len(original)),
                                 (header + '好\t5\n'.encode(), len(original))]:
            with self.subTest(malformed=malformed, limit=limit), self.assertRaises(ValueError):
                VERIFIER.original_table(malformed, 'reading-map-v1', limit)


class NativeLibrarySetTest(unittest.TestCase):
    def names(self, abis):
        return {f'lib/{abi}/{library}' for abi in abis for library in VERIFIER.REQUIRED_LIBRARIES}

    def test_three_complete_abis_pass(self):
        VERIFIER.verify_native_libraries(self.names(VERIFIER.SUPPORTED_ABIS), VERIFIER.SUPPORTED_ABIS)

    def test_every_required_library_is_checked_in_every_abi(self):
        complete = self.names(VERIFIER.SUPPORTED_ABIS)
        for abi in VERIFIER.SUPPORTED_ABIS:
            for library in VERIFIER.REQUIRED_LIBRARIES:
                with self.subTest(abi=abi, library=library), self.assertRaisesRegex(ValueError, 'Missing required'):
                    VERIFIER.verify_native_libraries(complete - {f'lib/{abi}/{library}'}, VERIFIER.SUPPORTED_ABIS)

    def test_entire_missing_abi_is_rejected(self):
        with self.assertRaisesRegex(ValueError, 'native ABI'):
            VERIFIER.verify_native_libraries(self.names({'x86_64'}), VERIFIER.SUPPORTED_ABIS)


class RuntimeIntegrityTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        self.previous = VERIFIER.ROOT
        VERIFIER.ROOT = self.root
        self.table = b'public dictionary fixture\n'
        self.table_path = 'dicts/public.dict.yaml'
        self.table_archive = lzma.compress(self.table, preset=6)
        self.table_spec = {'encoding': 'raw', 'bytes': len(self.table), 'sha256': self.digest(self.table),
                           'archiveBytes': len(self.table_archive), 'archiveSha256': self.digest(self.table_archive)}
        self.dictionary = b'public dictionary definition\n'
        self.sources = {'version': 'fixture', 'revision': 'reviewed', 'files': {
            self.table_path: self.digest(self.table), 'zeroinput_public.dict.yaml': self.digest(self.dictionary)}}
        self.write_json('tools/dictionaries/sources.lock.json', {
            'version': self.sources['version'], 'revision': self.sources['revision'],
            'tables': ['public'], 'preparedFiles': self.sources['files']})
        self.write_json('tools/resources/catalog.json', {'packs': []})
        self.runtime = b'reviewed public runtime fixture'
        self.jni = b'reviewed public JNI fixture'
        self.lock = {'libraries': {'x86_64': self.digest(self.runtime)}, 'jni': {'x86_64': self.digest(self.jni)}}
        self.write_json('tools/onnxruntime/runtime.lock.json', self.lock)
        self.prebuilt = b'reviewed public prebuilt fixture'
        self.prebuilt_files = ['zeroinput_public.table.bin.xz', 'zeroinput_public.reverse.bin.xz',
                               'zeroinput_pinyin.prism.bin.xz']
        self.prebuilt_manifest = {'files': {name: {'archiveBytes': len(self.prebuilt),
                                                  'archiveSha256': self.digest(self.prebuilt)}
                                           for name in self.prebuilt_files}}
        self.write_json('engine-rime/prebuilt/rime/prebuilt/manifest.json', self.prebuilt_manifest)

    def tearDown(self):
        VERIFIER.ROOT = self.previous
        self.directory.cleanup()

    @staticmethod
    def digest(data):
        return hashlib.sha256(data).hexdigest()

    def write_json(self, name, data):
        path = self.root / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data))

    def apk(self, runtime, jni, abi='x86_64', prebuilt=True, prebuilt_data=None, manifest=None, timing=False):
        path = self.root / 'fixture.apk'
        with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as archive:
            archive.writestr('assets/rime/public-dictionaries.json', json.dumps(self.sources))
            archive.writestr('assets/rime/zeroinput_public.dict.yaml', self.dictionary)
            archive.writestr('assets/rime/dictionary-archives.json', json.dumps(
                manifest if manifest is not None else {'format': 1, 'files': {self.table_path: self.table_spec}}))
            archive.writestr('assets/rime/' + self.table_path + '.xz', self.table_archive,
                             compress_type=zipfile.ZIP_STORED)
            if prebuilt:
                archive.writestr('assets/rime/prebuilt/manifest.json', json.dumps(self.prebuilt_manifest))
                for name in self.prebuilt_files:
                    archive.writestr('assets/rime/prebuilt/' + name,
                                     self.prebuilt if prebuilt_data is None else prebuilt_data,
                                     compress_type=zipfile.ZIP_STORED)
            archive.writestr('assets/glide-zh.tsv', b'public fixture')
            for index in range(3972):
                archive.writestr(f'assets/emoji/18.0/images/{index}.webp', b'public artwork fixture')
            archive.writestr(f'lib/{abi}/libzeroinput_rime.so', b'public Rime fixture')
            archive.writestr(f'lib/{abi}/libc++_shared.so', b'public C++ fixture')
            extra = (b'Java_dev_zeroinput_ime_localmodel_PublicLocalTextTiming_start',) if timing else ()
            archive.writestr(f'lib/{abi}/libzeroinput_local_inference.so', local_library(extra=extra))
            if runtime is not None:
                archive.writestr(f'lib/{abi}/libonnxruntime.so', runtime)
            if jni is not None:
                archive.writestr(f'lib/{abi}/libonnxruntime4j_jni.so', jni)
        return path

    def test_reviewed_libraries_need_no_generated_verification_stamp(self):
        VERIFIER.verify(self.apk(self.runtime, self.jni), 'lite')

    def test_timing_build_cannot_pass_as_a_delivery_apk(self):
        with self.assertRaisesRegex(ValueError, 'JNI exports'):
            VERIFIER.verify(self.apk(self.runtime, self.jni, timing=True), 'lite')

    def test_optional_weights_cannot_be_bundled_with_the_runtime(self):
        for name in ('Qwen3-0.6B.GGUF', 'weights-00002-of-00002.gguf', 'model.int8.onnx', 'speech.ONNX'):
            apk = self.apk(self.runtime, self.jni)
            with zipfile.ZipFile(apk, 'a') as archive:
                archive.writestr('assets/test/' + name, b'public fixture')
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'Optional local model weights'):
                VERIFIER.verify(apk, 'lite')

    def test_generation_identity_and_dictionary_definition_match_the_reviewed_sources(self):
        self.dictionary += b'changed'
        with self.assertRaises(ValueError):
            VERIFIER.verify(self.apk(self.runtime, self.jni), 'lite')
        self.dictionary = b'public dictionary definition\n'
        self.sources['files'][self.table_path] = '0' * 64
        with self.assertRaises(ValueError):
            VERIFIER.verify(self.apk(self.runtime, self.jni), 'lite')

    def test_android_deployment_metadata_must_match_the_archive_and_restored_table(self):
        for field in ('bytes', 'archiveBytes', 'sha256', 'archiveSha256', 'format'):
            with self.subTest(field=field):
                spec = dict(self.table_spec)
                manifest = {'format': 1, 'files': {self.table_path: spec}}
                if field == 'format':
                    manifest[field] = 2
                else:
                    spec[field] = 1 if field.endswith('ytes') else '0' * 64
                with self.assertRaises(ValueError):
                    VERIFIER.verify(self.apk(self.runtime, self.jni, manifest=manifest), 'lite')

    def test_tampered_library_and_matching_generated_stamp_still_fail(self):
        for runtime, jni in [(b'tampered', self.jni), (self.runtime, b'tampered')]:
            self.write_json('build/onnx-maven/dev/zeroinput/onnxruntime-reduced/1.26.0-zero2/verification.json',
                            {'libraries': {'x86_64': self.digest(runtime)}, 'jni': {'x86_64': self.digest(jni)}})
            with self.assertRaises(ValueError):
                VERIFIER.verify(self.apk(runtime, jni), 'lite')

    def test_missing_or_unsupported_runtime_is_rejected(self):
        for runtime, jni in [(None, self.jni), (self.runtime, None), (None, None)]:
            with self.assertRaises(ValueError):
                VERIFIER.verify(self.apk(runtime, jni), 'lite')
        with self.assertRaises(ValueError):
            VERIFIER.verify(self.apk(self.runtime, self.jni, 'unknown'), 'lite')

    def test_missing_or_changed_prebuilt_assets_are_rejected(self):
        for options in ({'prebuilt': False}, {'prebuilt_data': b'changed'}):
            with self.assertRaises(ValueError):
                VERIFIER.verify(self.apk(self.runtime, self.jni, **options), 'lite')

    def test_integrity_gate_cannot_be_disabled_by_python_optimization(self):
        path = self.apk(b'tampered', self.jni)
        script = ('import sys; from pathlib import Path; '
                  'sys.path.insert(0, sys.argv[1]); import test_resource_integrity as test; '
                  'test.VERIFIER.ROOT = Path(sys.argv[2]); '
                  'test.VERIFIER.verify(Path(sys.argv[3]), "lite")')
        result = subprocess.run([sys.executable, '-O', '-c', script, str(Path(__file__).parent),
                                 str(self.root), str(path)], capture_output=True, text=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn('Unverified ONNX runtime', result.stderr)


if __name__ == '__main__':
    unittest.main()
