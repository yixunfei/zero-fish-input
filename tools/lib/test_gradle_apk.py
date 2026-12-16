import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from gradle_apk import debug_apk, verify_installed_apk


class GradleApkTest(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.build = self.root / 'app/build'
        self.test = {'filters': [], 'outputFile': 'fixture.apk'}
        self.x86 = {'filters': [{'filterType': 'ABI', 'value': 'x86_64'}], 'outputFile': 'app.apk'}

    def publish(self, location, variant, elements):
        directory = self.build / location / 'apk' / ('debug' if variant == 'debug' else 'androidTest/debug')
        directory.mkdir(parents=True, exist_ok=True)
        for name in ('fixture.apk', 'app.apk'):
            (directory / name).write_text(location)
        metadata = {'variantName': variant, 'applicationId': 'dev.zeroinput.ime.debug' +
                    ('.test' if variant == 'debugAndroidTest' else ''), 'elements': elements}
        listing = directory / 'output-metadata.json'
        listing.write_text(json.dumps(metadata))
        task = variant[0].upper() + variant[1:]
        locator = (self.build / 'intermediates/apk_ide_redirect_file' / variant /
                   f'create{task}ApkListingFileRedirect/redirect.txt')
        locator.parent.mkdir(parents=True, exist_ok=True)
        locator.write_text('listingFile=../../../../' + listing.relative_to(self.build).as_posix())
        return locator, listing

    def test_relocated_listings_are_independent_and_select_the_exact_abi(self):
        for location in ('outputs', 'intermediates', 'outputs'):
            self.publish(location, 'debug', [self.test, self.x86])
            other = 'outputs' if location == 'intermediates' else 'intermediates'
            self.publish(other, 'debugAndroidTest', [self.test])
            self.assertEqual(location, debug_apk(self.root, 'debug', 'x86_64').read_text())
            self.assertEqual(other, debug_apk(self.root, 'debugAndroidTest').read_text())
            with self.assertRaises(ValueError):
                debug_apk(self.root, 'debug', 'arm64-v8a')

    def test_no_fallback_when_current_test_output_or_locator_is_missing(self):
        self.publish('outputs', 'debugAndroidTest', [self.test])
        locator, listing = self.publish('intermediates', 'debugAndroidTest', [self.test])
        for path in (listing.with_name('fixture.apk'), listing, locator):
            path.unlink()
            with self.assertRaises(FileNotFoundError):
                debug_apk(self.root, 'debugAndroidTest')

    def test_only_a_single_installed_base_with_the_expected_hash_is_accepted(self):
        base = 'package:/data/app/fixture/base.apk\n'
        digest = '1' * 64
        for paths, actual in ((base + base, digest), ('', digest), (base, ''), (base, '0' * 64)):
            with self.assertRaises(RuntimeError):
                verify_installed_apk(lambda *args: paths if args[1] == 'pm' else actual, 'fixture', digest)
        verify_installed_apk(lambda *args: base if args[1] == 'pm' else digest + '  base.apk', 'fixture', digest)
        nested = 'package:/data/app/~~prefix==/fixture-abc==/base.apk\n'
        verify_installed_apk(lambda *args: nested if args[1] == 'pm' else digest + '  base.apk', 'fixture', digest)

    def test_rejects_ambiguous_filtered_or_misidentified_instrumentation(self):
        for entries in ([], [self.test, self.x86], [self.x86], [dict(self.test, outputFile='../app.apk')]):
            self.publish('outputs', 'debugAndroidTest', entries)
            with self.assertRaises(ValueError):
                debug_apk(self.root, 'debugAndroidTest')
        locator, listing = self.publish('outputs', 'debugAndroidTest', [self.test])
        listing.write_text(listing.read_text().replace('.debug.test', '.debug'))
        with self.assertRaises(ValueError):
            debug_apk(self.root, 'debugAndroidTest')
        for line in ('listingFile=../../../../../outside.json', 'listingFile=a\nlistingFile=b'):
            locator.write_text(line)
            with self.assertRaises(ValueError):
                debug_apk(self.root, 'debugAndroidTest')


if __name__ == '__main__':
    unittest.main()
