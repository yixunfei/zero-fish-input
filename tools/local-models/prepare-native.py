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


def obtain(spec, destination):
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
    return archive


def prepare(spec, destination):
    archive = obtain(spec, destination)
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
        if spec['directory'].startswith('sherpa-ncnn-'):
            # Upstream command-line readers terminate the process on file errors.
            # In the IME these errors must unwind to the private JNI boundary.
            for source in (extracted / 'sherpa-ncnn/csrc').glob('*.cc'):
                text = source.read_text(encoding='utf-8')
                if 'exit(-1);' in text:
                    text = text.replace('exit(-1);', 'throw std::runtime_error("Model unavailable");')
                    source.write_text('// Modified by ZeroInput: unwind on model failure.\n#include <stdexcept>\n' + text,
                                      encoding='utf-8', newline='\n')
        output = destination / spec['directory']
        if output.exists():
            shutil.rmtree(output)
        extracted.replace(output)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('destination', type=Path)
    parser.add_argument("--speech", choices=("standard", "verify-vox"))
    args = parser.parse_args()
    root = args.destination.resolve()
    root.mkdir(parents=True, exist_ok=True)
    if args.speech:
        from speech_sources import prepare_speech

        def fetch(name, url, size, sha256):
            return obtain(dict(archive=name, url=url, bytes=size, sha256=sha256), root)

        prepare_speech(root, fetch, verified, args.speech == "verify-vox")
        raise SystemExit(0)
    specs = json.loads(Path(__file__).with_name('native-sources.lock.json').read_text(encoding='utf-8'))
    for entry in specs.values():
        prepare(entry, root)
