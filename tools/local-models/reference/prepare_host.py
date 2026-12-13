"""Build the public JVM checker offline and export just the public carrier to a fresh folder."""

import argparse
import json
import os
from pathlib import Path
import subprocess
import sys
import tomllib

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(HERE.parent))
from context_trace import public_sections


def classpath(home):
    classes = ROOT / 'security/build/tmp/kotlin-classes/debug'
    if not (classes / 'dev/zeroinput/security/message/MessageEnvelope.class').is_file():
        raise ValueError('Compile the security module Debug classes first')
    dependencies = home / 'caches/modules-2/files-2.1'
    with (ROOT / 'gradle/libs.versions.toml').open('rb') as source:
        versions = tomllib.load(source)['versions']
    entries = [classes]
    for group, name, version in (('org.jetbrains.kotlin', 'kotlin-stdlib', versions['kotlin']),
                                 ('org.bouncycastle', 'bcprov-jdk18on', versions['bcprov']),
                                 ('com.google.crypto.tink', 'tink-android', versions['tink'])):
        jars = list((dependencies / group / name / version).glob(f'*/{name}-{version}.jar'))
        if len(jars) != 1:
            raise ValueError(f'Expected one cached {name} {version} in the selected Gradle user home')
        entries.extend(jars)
    return os.pathsep.join(map(str, entries))


def prepare(output, home, *, drawing=False, botanical=False):
    dependencies = classpath(home.resolve())
    if drawing or botanical:
        dependencies += os.pathsep + str(ROOT / 'ime-core/build/tmp/kotlin-classes/debug')
        sources = [ROOT / 'tools/themed-verse/CompactSevenReview.java', HERE / 'PublicCompact.java']
        fixture = 'compact-botanical-v1.json' if botanical else 'compact-mandarin-context-v1.json'
    else:
        sources = [HERE / 'PublicContext.java']
        fixture = 'mandarin-context-v1.json'
    records = json.loads((HERE.parent / 'fixtures' / fixture).read_bytes())
    raw = '\n\n'.join(item['text'] for item in records).encode()
    public_sections(raw, drawing=drawing, botanical=botanical)
    output.mkdir(parents=True, exist_ok=False)
    classes = output / 'classes'
    classes.mkdir()
    subprocess.run(['javac', '-proc:none', '-encoding', 'UTF-8', '-cp', dependencies,
                    '-d', classes, *sources], check=True, timeout=60)
    (output / 'carrier.txt').write_bytes(raw)
    print(str(classes.resolve()) + os.pathsep + dependencies)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--drawing', action='store_true', help='Select only the compact public drawing questions')
    group.add_argument('--botanical', action='store_true', help='Select only the one-paragraph botanical questions')
    parser.add_argument('--gradle-home', type=Path, default=Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')))
    args = parser.parse_args()
    prepare(args.output, args.gradle_home, drawing=args.drawing, botanical=args.botanical)
