"""Cross-check the public compact fixture using the two existing offline implementations."""

import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
from tempfile import TemporaryDirectory
from typing import NamedTuple

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from reference.prepare_host import HERE, ROOT, classpath
import brief_drawing_reference as brief
import compact_answer_reference as compact
import context_question_reference as context
from context_trace import RecordedPath, verify as verify_trace
from rolling_capacity import Capacity
from test_locked_answer_reference import PublicRows, Replay, SOURCES, REPLIES


PHRASE = b'public calibration passphrase v1'
SAMPLE = b'public sectioned password'
LENGTHS = (1, 25, 28, 29, 92, 93, 156)


class Boundary(NamedTuple):
    length: int
    salt: bytes
    wire: bytes
    carrier: bytes


def isolated_check(cp, carrier, expected):
    # The sender's salt, source text, packet length and fixture file are absent from the arguments.
    result = subprocess.run([sys.executable, '-I', '-S', '-B', HERE / 'read_synthetic.py', cp],
                            input=carrier, capture_output=True, timeout=150)
    if expected is None:
        if result.returncode != 1 or result.stdout or result.stderr:
            raise ValueError('Expected silent rejection of the modified public carrier')
    elif result.returncode or result.stdout != expected:
        raise ValueError('Unexpected isolated public recovery result')


def frozen_boundaries(derive):
    fixture = json.loads((HERE.parent / 'fixtures/compact-context-boundaries-v1.json').read_bytes())
    if sha256(json.dumps(fixture, sort_keys=True).encode()).hexdigest() != (
            'f72d68d9f8259eee049a6fe859e4742a13a105f2219309883cfd1783bb38f66e'):
        raise ValueError('Use the frozen public length exercise')
    if fixture['profile'] != compact.CONTEXT_PROFILE.hex():
        raise ValueError('Wrong public context profile')

    for length, case in zip(LENGTHS, fixture['cases'], strict=True):
        size = compact.envelope_size(length)
        wire = bytes.fromhex(case['wire'])
        if case['length'] != length or len(wire) != size:
            raise ValueError('Invalid frozen public boundary')
        salt = bytes.fromhex(case['salt'])
        frozen = compact.encode_context(SOURCES, PublicRows(), salt, derive, lambda _: wire).encode()
        if sha256(frozen).hexdigest() != case['carrier_sha256']:
            raise ValueError('Changed public boundary carrier')
        yield Boundary(length, salt, wire, frozen)


def verify_boundaries(cp, java, pipe):
    def derive(salt):
        return java(salt, 'derive')

    for length, _, wire, frozen in frozen_boundaries(derive):
        size = len(wire)
        message = (SAMPLE * 7)[:length]
        isolated_check(cp, frozen, sha256(message).digest())

        def seal(binding):
            fresh = java(binding, 'seal', str(length))
            compact.validate_wire(fresh)
            if len(fresh) != size or pipe('open', binding, fresh) != message:
                raise ValueError('Fresh JVM envelope disagrees with the Rust reader')
            return fresh

        fresh = compact.encode_context(SOURCES, PublicRows(), secrets.token_bytes(16), derive, seal).encode()
        isolated_check(cp, fresh, sha256(message).digest())
        if length in (28, 92, 156):
            # Alter a visible fact. The synthetic rows stay fixed, so only the binding changes.
            if frozen.count(b'14:20') != 1:
                raise ValueError('Expected one public time')
            isolated_check(cp, frozen.replace(b'14:20', b'14:21'), None)
        if length == 156:
            isolated_check(cp, frozen[:-1], None)
            isolated_check(cp, frozen + b'\n', None)
            # Keep the interval mapping valid so the wrong public credential reaches authentication.
            def wrong_credential(binding):
                return pipe('seal', binding, message, phrase=b'public calibration passphrase v2')

            wrong = compact.encode_context(SOURCES, PublicRows(), secrets.token_bytes(16), derive, wrong_credential)
            isolated_check(cp, wrong.encode(), None)
        print(f'Isolated receipt of {length} bytes in {size}-byte frozen and fresh envelopes', flush=True)


def verify_recorded_context(derive, authenticate, open_rust, *, botanical=False):
    """Check the same public trace as the device runner, then independently rebuild its text."""
    name = 'compact-botanical-v1.json' if botanical else 'compact-mandarin-context-v1.json'
    profile = brief.PROFILE if botanical else compact.CONTEXT_PROFILE
    records = json.loads((HERE.parent / 'fixtures' / name).read_bytes())
    text = '\n\n'.join(item['text'] for item in records)
    openings = tuple(context.receiver_cues(text))
    recovered = {}

    def check(data):
        binding, wire = data[:32], data[32:]
        digest = authenticate(binding, wire)
        if digest != sha256(SAMPLE).digest() or open_rust(binding, wire) != SAMPLE:
            raise ValueError('Public payload mismatch')
        recovered.update(binding=binding, wire=wire)
        return digest

    def root(salt):
        recovered['salt'] = salt
        return derive(salt)

    verify_trace(records, root, check, drawing=not botanical, botanical=botanical)

    def seal(binding):
        if binding != recovered['binding']:
            raise ValueError('Changed public source binding')
        return recovered['wire']

    capacity = Capacity(compact.partition(len(recovered['wire']), compact.PARTS))
    rebuilt = compact._encode(openings, RecordedPath(records), profile, recovered['salt'], derive, seal,
                              observe=capacity.observe)
    if rebuilt != text:
        raise ValueError('Noncanonical public compact carrier')
    result = capacity.report()
    if result['completed_bits'] != result['required_bits']:
        raise ValueError('Incomplete public block accounting')
    print('Public botanical capacity:' if botanical else 'Public drawing capacity:', json.dumps(result), flush=True)
    print(f'Authenticated {name} in Rust and JVM and rebuilt the exact carrier', flush=True)


def verify(cp, rust):
    def java(data, *args):
        return subprocess.run(['java', '-cp', cp, 'PublicCompact', *args], input=data, check=True,
                              capture_output=True, timeout=60).stdout

    def reject(data, *args):
        try:
            java(data, *args)
        except subprocess.CalledProcessError as failure:
            if failure.returncode == 1 and not failure.stdout:
                return
        raise ValueError('Expected the public JVM checker to fail without output')

    def pipe(operation, binding, data, *, phrase=PHRASE):
        return subprocess.run([rust, operation, 'passphrase'], input=phrase + binding + data, check=True,
                              stdout=subprocess.PIPE, timeout=30).stdout

    def require(condition):
        if not condition:
            raise ValueError('Public compact fixture mismatch')

    fixture = json.loads((HERE.parent / 'fixtures/compact-public-answers-v1.json').read_bytes())
    require(fixture['profile'] == compact.PROFILE.hex() and fixture['length'] == len(SAMPLE))
    binding = bytes.fromhex(fixture['binding'])
    valid = binding + bytes.fromhex(fixture['wire'])
    reject(valid, 'check', str(len(SAMPLE)))
    reject(valid[:-1], 'check')
    reject(valid + b'\0', 'check')
    reject(valid[:-1] + bytes([valid[-1] ^ 1]), 'check')
    reject(binding + pipe('seal', binding, SAMPLE, phrase=b'public calibration passphrase v2'), 'check')
    reject(binding + pipe('seal', binding, b'X' * len(SAMPLE)), 'check')
    reject(binding, 'seal', '0')
    reject(binding, 'seal', '157')

    def seal(context):
        require(context == binding)
        return bytes.fromhex(fixture['wire'])

    def derive(salt):
        return java(salt, 'derive')

    def authenticate(context, wire):
        return java(context + wire, 'check')

    text = compact.encode_fixture(SOURCES, REPLIES, PublicRows(), bytes.fromhex(fixture['salt']), derive, seal)
    require(sha256(text.encode()).hexdigest() == fixture['carrier_sha256'])
    require(compact.decode_fixture(text, Replay(), derive, authenticate) == sha256(SAMPLE).digest())
    print('Recovered the frozen public sample using synthetic rows', flush=True)
    for botanical in (False, True):
        verify_recorded_context(derive, authenticate, lambda source, wire: pipe('open', source, wire),
                                botanical=botanical)
    verify_boundaries(cp, java, pipe)
    for length in LENGTHS:
        message = (SAMPLE * 7)[:length]
        rust_wire = pipe('seal', binding, message)
        require(len(rust_wire) == compact.envelope_size(length))
        compact.validate_wire(rust_wire)
        require(java(binding + rust_wire, 'check') == sha256(message).digest())
        print(f'Passed fresh Rust to JVM rejection and recovery checks for {length} public bytes', flush=True)
    oversized = pipe('seal', binding, (SAMPLE * 7)[:157])
    reject(binding + oversized, 'check')
    try:
        compact.validate_wire(oversized)
    except ValueError:
        print('Rejected excess lengths, incorrect credentials, damaged inputs and altered public samples', flush=True)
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
