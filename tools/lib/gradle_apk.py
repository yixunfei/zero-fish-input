"""Locate the current Gradle debug outputs for standalone Android test drivers."""
import hashlib
import json
from pathlib import Path
import re


def sha(path: Path) -> str:
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def verify_installed_apk(adb, package: str, digest: str) -> None:
    remote = adb('shell', 'pm', 'path', package).strip()
    match = re.fullmatch(r'package:(/data/app/[\w./=+~\-]+/base\.apk)', remote)
    if not match:
        raise RuntimeError('Expected one installed base APK')
    result = adb('shell', 'sha256sum', match.group(1)).split()
    if not result or result[0] != digest:
        raise RuntimeError('Installed APK mismatch')


def debug_apk(project: Path, variant: str, abi: str | None = None) -> Path:
    """Require an ABI split for the app and one unfiltered APK for instrumentation."""
    if variant == 'debug' and abi:
        package = 'dev.zeroinput.ime.debug'
    elif variant == 'debugAndroidTest' and abi is None:
        package = 'dev.zeroinput.ime.debug.test'
    else:
        raise ValueError('Unexpected debug variant or ABI')

    build = (project / 'app/build').resolve()
    task = variant[0].upper() + variant[1:]
    locator = (build / 'intermediates/apk_ide_redirect_file' / variant /
               f'create{task}ApkListingFileRedirect/redirect.txt')
    lines = locator.read_text(encoding='utf-8').splitlines()
    paths = [Path(line.removeprefix('listingFile=')) for line in lines if line.startswith('listingFile=')]
    if len(paths) != 1 or paths[0].anchor:
        raise ValueError('Expected one relative Gradle APK listing')
    listing = (locator.parent / paths[0]).resolve()
    if not listing.is_relative_to(build) or listing.name != 'output-metadata.json':
        raise ValueError('Invalid Gradle APK listing location')
    metadata = json.loads(listing.read_text(encoding='utf-8'))
    if metadata['applicationId'] != package or metadata['variantName'] != variant:
        raise ValueError('Unexpected Gradle APK identity')

    outputs = metadata['elements']
    if abi:
        outputs = [entry for entry in outputs if entry['filters'] == [{'filterType': 'ABI', 'value': abi}]]
    if len(outputs) != 1 or (not abi and outputs[0]['filters'] != []):
        raise ValueError('Expected one matching Gradle APK')
    name = outputs[0]['outputFile']
    if Path(name).name != name or not name.endswith('.apk'):
        raise ValueError('Expected an APK filename beside its metadata')
    apk = (listing.parent / name).resolve(strict=True)
    if apk.parent != listing.parent or not apk.is_file():
        raise ValueError('Invalid Gradle APK output')
    return apk
