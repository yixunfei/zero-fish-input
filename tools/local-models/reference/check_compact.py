"""Cross-check the public compact fixture using the two existing offline implementations."""

import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

from prepare_host import HERE, ROOT, classpath
import compact_answer_reference as compact
import context_question_reference as context
from context_trace import RecordedPath, trace_digest
from test_locked_answer_reference import PublicRows, Replay, SOURCES, REPLIES


PHRASE = b'public calibration passphrase v1'
SAMPLE = b'public sectioned password'


def verify_recorded_context(derive, authenticate, open_rust):
    """Use the public replay only. Reconstruct the wire and salt before checking any sender-side expectation."""
    records = json.loads((HERE.parent / 'fixtures/compact-mandarin-context-v1.json').read_bytes())
    if trace_digest(records) != '35fe44bb25717283f08a3ae3bfd5fe700ddec5137c9ba0b12169f8badbe8d6ad':
        raise ValueError('Changed public context trace')
    text = '\n\n'.join(item['text'] for item in records)
    openings = tuple(context.receiver_cues(text))
    reader = RecordedPath(records)
    recovered = {}

    def check(binding, wire):
        digest = authenticate(binding, wire)
        if digest != sha256(SAMPLE).digest() or open_rust(binding, wire) != SAMPLE:
            raise ValueError('Public payload mismatch')
        recovered.update(binding=binding, wire=wire)
        return digest

    def root(salt):
        recovered['salt'] = salt
        return derive(salt)

    compact._decode(text, reader, compact.CONTEXT_PROFILE, reader.replay, root, check)
    if sha256(recovered['wire']).hexdigest() != '9ffb7b0f19967334227fcf0b6b316c0941939324bb6567d35c443223a9a1181b':
        raise ValueError('Unexpected authenticated public wire')

    def seal(binding):
        if binding != recovered['binding']:
            raise ValueError('Changed public source binding')
        return recovered['wire']

    rebuilt = compact._encode(openings, RecordedPath(records), compact.CONTEXT_PROFILE, recovered['salt'], derive, seal)
    if rebuilt != text:
        raise ValueError('Noncanonical public compact carrier')
    print('Replayed the public drawing questions, authenticated in Rust and JVM and rebuilt the exact carrier',
          flush=True)


def verify(cp, rust):
    def java(data, *args):
        return subprocess.run(['java', '-cp', cp, 'PublicCompact', *args], input=data, check=True,
                              stdout=subprocess.PIPE, timeout=60).stdout

    def pipe(operation, binding, data):
        return subprocess.run([rust, operation, 'passphrase'], input=PHRASE + binding + data, check=True,
                              stdout=subprocess.PIPE, timeout=30).stdout

    def require(condition):
        if not condition:
            raise ValueError('Public compact fixture mismatch')

    fixture = json.loads((HERE.parent / 'fixtures/compact-public-answers-v1.json').read_bytes())
    require(fixture['profile'] == compact.PROFILE.hex() and fixture['length'] == len(SAMPLE))
    binding = bytes.fromhex(fixture['binding'])

    def seal(context):
        require(context == binding)
        return bytes.fromhex(fixture['wire'])

    def derive(salt):
        return java(salt, 'derive')

    def authenticate(context, wire):
        return java(context + wire, 'check', str(len(SAMPLE)))

    text = compact.encode_fixture(SOURCES, REPLIES, PublicRows(), bytes.fromhex(fixture['salt']), derive, seal)
    require(sha256(text.encode()).hexdigest() == fixture['carrier_sha256'])
    require(compact.decode_fixture(text, Replay(), derive, authenticate) == sha256(SAMPLE).digest())
    print('Recovered the frozen public sample using synthetic rows', flush=True)
    verify_recorded_context(derive, authenticate, lambda source, wire: pipe('open', source, wire))
    for length in (1, 25, 28, 29, 92, 93, 156):
        message = (SAMPLE * 7)[:length]
        rust_wire = pipe('seal', binding, message)
        jvm_wire = java(binding, 'seal', str(length))
        compact.validate_wire(rust_wire)
        compact.validate_wire(jvm_wire)
        require(java(binding + rust_wire, 'check', str(length)) == sha256(message).digest())
        require(pipe('open', binding, jvm_wire) == message)
        print(f'Passed both directions and JVM rejection checks for {length} public bytes', flush=True)
    try:
        compact.validate_wire(pipe('seal', binding, (SAMPLE * 7)[:157]))
    except ValueError:
        return
    raise ValueError('Accepted an oversize public envelope')


def run(args):
    with TemporaryDirectory() as output:
        cp = os.pathsep.join((output, classpath(args.gradle_home.resolve()),
                              str(ROOT / 'ime-core/build/tmp/kotlin-classes/debug')))
        subprocess.run(['javac', '-proc:none', '-encoding', 'UTF-8', '-cp', cp, '-d', output,
                        ROOT / 'tools/themed-verse/CompactSevenReview.java', HERE / 'PublicCompact.java'],
                       check=True, timeout=60)
        verify(cp, args.rust.resolve(strict=True))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('rust', type=Path)
    parser.add_argument('--gradle-home', type=Path, default=Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle')))
    run(parser.parse_args())
