"""Round-trip the public table packer through the independent APK decoder."""
import hashlib
import json
import lzma
from pathlib import Path
import runpy
import tempfile
import unittest
from unittest.mock import patch

import compress
from prepare import TABLES


original_table = runpy.run_path(str(Path(__file__).parents[1] / 'resources/verify-apk.py'))['original_table']


class TableCompressionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        self.source, self.target = root / 'source', root / 'packaged'
        (self.source / 'dicts').mkdir(parents=True)
        self.tables = {}
        for table in TABLES:
            name = f'dicts/{table}.dict.yaml'
            # Alternate readings, unusual characters and nonnumeric weights stay verbatim.
            data = (f'# {table}\n...\n银行\tyin hang\t100\n行走\txing zou\t50\n'
                    '同行\ttong hang\t003\n𠀀\the\t7\nA股\ta gu\t5\n公开\tgong kai\t1%\n\n').encode()
            self.tables[name] = data
            (self.source / name).write_bytes(data)
        metadata = {'files': {name: hashlib.sha256(data).hexdigest() for name, data in self.tables.items()}}
        (self.source / 'public-dictionaries.json').write_text(json.dumps(metadata), encoding='utf-8')

    def prepare(self):
        with patch.multiple(compress, SOURCE=self.source, TARGET=self.target):
            compress.prepare()

    def test_selected_tables_preserve_every_byte_under_the_existing_decoder_limit(self):
        self.prepare()
        manifest = json.loads((self.target / 'dictionary-archives.json').read_text(encoding='utf-8'))
        self.assertEqual(1, manifest['format'])
        self.assertEqual(self.tables.keys(), manifest['files'].keys())
        raw = {'zi', 'cuoyin', 'fangyan', 'taifeng'}
        for name, source in self.tables.items():
            with self.subTest(table=name):
                entry = manifest['files'][name]
                encoding = 'raw' if Path(name).name.split('.')[0] in raw else 'reading-map-v1'
                self.assertEqual(encoding, entry['encoding'])
                archive = (self.target / (name + '.xz')).read_bytes()
                self.assertEqual(len(archive), entry['archiveBytes'])
                self.assertEqual(hashlib.sha256(archive).hexdigest(), entry['archiveSha256'])
                decoder = lzma.LZMADecompressor(format=lzma.FORMAT_XZ, memlimit=16 * 1024 * 1024)
                payload = decoder.decompress(archive)
                self.assertTrue(decoder.eof and not decoder.unused_data)
                self.assertEqual(lzma.CHECK_CRC64, decoder.check)
                self.assertEqual(len(source), entry['bytes'])
                self.assertEqual(hashlib.sha256(source).hexdigest(), entry['sha256'])
                self.assertEqual(source, original_table(payload, encoding, len(source)))

    def test_changed_source_cannot_be_published_in_an_archive_manifest(self):
        (self.source / 'dicts/lianxiang.dict.yaml').write_bytes(b'changed\n')
        with self.assertRaisesRegex(ValueError, 'Unverified dictionary'):
            self.prepare()
        self.assertFalse((self.target / 'dictionary-archives.json').exists())
