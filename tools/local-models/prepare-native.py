"""Prepare the pinned local CPU sources on the development host."""

import argparse
import hashlib
import json
from pathlib import Path
import shutil
import tarfile
import tempfile
import urllib.request
import zipfile


def verified(file, spec):
    if not file.is_file() or file.stat().st_size != spec['bytes']:
        return False
    with file.open('rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest() == spec['sha256']


def prepare(spec, destination):
    archives = destination / 'archives'
    archives.mkdir(exist_ok=True)
    archive = archives / spec['archive']
    if not verified(archive, spec):
        with tempfile.TemporaryDirectory(dir=archives) as directory:
            downloaded = Path(directory) / archive.name
            with urllib.request.urlopen(spec['url'], timeout=45) as source, downloaded.open('wb') as out:
                remaining = spec['bytes']
                while block := source.read(min(1 << 20, remaining + 1)):
                    remaining -= len(block)
                    if remaining < 0:
                        raise ValueError('Native source archive exceeds its reviewed size')
                    out.write(block)
            if not verified(downloaded, spec):
                raise ValueError('Native source archive failed verification')
            downloaded.replace(archive)
    with tempfile.TemporaryDirectory(dir=destination) as directory:
        stage = Path(directory)
        if archive.suffix == '.zip':
            with zipfile.ZipFile(archive) as data:
                data.extractall(stage)
        else:
            with tarfile.open(archive, 'r:gz') as data:
                data.extractall(stage, filter='data')
        extracted = stage / spec['directory']
        if not (extracted / 'CMakeLists.txt').is_file():
            raise ValueError('Unexpected native source layout')
        output = destination / spec['directory']
        if output.exists():
            shutil.rmtree(output)
        extracted.replace(output)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('destination', type=Path)
    root = parser.parse_args().destination.resolve()
    root.mkdir(parents=True, exist_ok=True)
    specs = json.loads(Path(__file__).with_name('native-sources.lock.json').read_text(encoding='utf-8'))
    for entry in specs.values():
        prepare(entry, root)
