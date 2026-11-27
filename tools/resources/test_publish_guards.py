import pathlib
import tempfile
import unittest
from unittest.mock import Mock


class PublicationGuardsTest(unittest.TestCase):
    def test_host_and_archive_checks_still_run_with_python_optimization(self):
        publisher = pathlib.Path(__file__).with_name('publish.py')
        namespace = {'__file__': str(publisher), '__name__': 'publisher_fixture'}
        exec(compile(publisher.read_text(encoding='utf-8'), str(publisher), 'exec', optimize=1), namespace)
        with self.assertRaisesRegex(ValueError, 'Unapproved resource publication host'):
            namespace['request']('fixture', 'https://example.invalid/upload')
        with tempfile.TemporaryDirectory() as directory:
            namespace['OUT'] = pathlib.Path(directory)
            archive = namespace['OUT'] / 'fixture.zip'
            archive.write_bytes(b'public fixture')
            release_lookup = Mock()
            namespace['find_release'] = release_lookup
            pack = {'url': 'https://example.invalid/fixture.zip',
                    'bytes': archive.stat().st_size, 'sha256': '0' * 64}
            with self.assertRaisesRegex(ValueError, 'does not match the reviewed catalog'):
                namespace['publish']('fixture', pack)
            release_lookup.assert_not_called()
