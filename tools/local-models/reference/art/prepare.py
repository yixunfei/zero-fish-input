"""Build the receiver DEX or a separate generation DEX for the two fixed public vectors."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1]))
from reference.prepare_host import ROOT, classpath
from reference.replay import MODEL
import context_trace as trace
import topic_continuation_reference as topic
import context_question_reference as context
import brief_drawing_reference as brief
import mandarin_source_reference as mandarin
from model_interval_rows import exponential_masses


SHORT_STYLE = '用一段中文给出具体建议和理由，不加标题。'


def short_profile():
    # Extend the exact compact reference. Runtime identity is logical and shared across ABIs.
    base = bytes.fromhex(trace.DRAWING_PROFILE) + bytes.fromhex(MODEL)
    fields = (context.SYSTEM, SHORT_STYLE, context.USER, context.ASSISTANT,
              json.loads((HERE.parents[1] / 'native-sources.lock.json').read_bytes())['llama']['directory'],
              'cpu-fixed-f32-ctx2048-batch32-thread1')
    return sha256(b'ZeroInput compact public short prompt v1\0' + base + '\0'.join(fields).encode()).hexdigest()


def sectioned_profile():
    return sha256(b'ZeroInput public section allocations v2\0' + bytes.fromhex(short_profile()) +
                  b'first=1,13,13,13,12,12,12,12;step=8;salt-and-length-in-first;'
                  b'carry=sentence-eos;tail=greedy-64;tokens=512').hexdigest()


def rules(*, fresh=False, short=False, sectioned=False):
    if sectioned and not short:
        raise ValueError('Fixed sections require the short public prompt')
    if short and not fresh:
        raise ValueError('Short prompts are exclusive to fresh public trials')
    # No sender paths, probability rows, model outputs, salts, or lengths from the sample.
    entries = dict(MODEL=MODEL, SYSTEM=context.SYSTEM, USER=context.USER, ASSISTANT=context.ASSISTANT,
                   DRAWING=context.STYLE, BOTANICAL=brief.STYLE, PROSE=mandarin.PROSE.pattern,
                   MEDIA=mandarin.MEDIA.pattern, SENTENCES=context.SENTENCES.pattern)
    if fresh:
        entries.update(DRAWING_PROFILE=trace.DRAWING_PROFILE, TITLE=topic.AUTHORED_TITLE_PATTERN.pattern)
        if short:
            entries.update(DRAWING=SHORT_STYLE, DRAWING_PROFILE=sectioned_profile() if sectioned else short_profile())
    else:
        for name in ('DRAWING', 'BOTANICAL'):
            for kind in ('CARRIER', 'PROFILE'):
                key = name + '_' + kind
                entries[key] = getattr(trace, key)
    yield 'final class Rules {'
    yield f'static final boolean SECTIONED = {str(sectioned).lower()};'
    for name, value in entries.items():
        yield f'static final String {name} = {json.dumps(value, ensure_ascii=False)};'
    blocked = (*topic.SPECIFIC, *topic.PROCEDURAL_CLAIMS, topic.DURATION,
               mandarin.MEASURE.pattern, context.focused.EXTRA.pattern)
    for name, items in [('BLOCKED', blocked), ('EXCLUDED', brief.EXCLUDED),
                        ('FORMALITIES', mandarin.FORMALITIES), ('ALIASES', tuple(mandarin.MEDIUM_NAMES)),
                        ('NAMES', tuple(mandarin.MEDIUM_NAMES.values()))]:
        values = ','.join(json.dumps(s, ensure_ascii=False) for s in items)
        yield 'static final String[] ' + name + ' = {' + values + '};'
    yield 'static final int[] MASS = {' + ','.join(map(str, exponential_masses())) + '};'
    yield '}'


def inputs(classpath):
    from reference.send_public import fixture
    yield 'final class Inputs {'
    yield f'static final String PAYLOAD = "{trace.PAYLOAD}";'
    for name in ('DRAWING', 'BOTANICAL'):
        openings, salt, _, wire = fixture(classpath, name == 'BOTANICAL')
        values = ','.join(json.dumps(s, ensure_ascii=False) for s in openings)
        yield 'static final String[] ' + name + ' = {' + values + '};'
        yield f'static final String {name}_SALT = "{salt.hex()}";'
        yield f'static final String {name}_WIRE = "{wire.hex()}";'
        envelope = getattr(trace, name + '_ENVELOPE')
        yield f'static final String {name}_ENVELOPE = "{envelope}";'
    yield '}'


def verify_layout(dex, sections, sender, *, synthetic=False):
    # These two frozen documents contain BMP text only. Check the literal UTF-8 strings
    # in our local D8 output to catch accidental fixture inclusion, not as a trust check.
    if (len(dex) > 1024 * 1024 or not dex.startswith(b'dex\n') or b'LPublicReceiver;' not in dex
            or any((marker in dex) != sender for marker in (b'LInputs;', b'LPublicSender;'))
            or (b'LPublicBoundaries;' in dex) != synthetic or (synthetic and sender)):
        raise ValueError('Unexpected public DEX role')
    # The receiver knows the public carrier allowlist and profile, but never the answers
    # against which the host will check its independent computation.
    if not sender:
        folded = dex.lower()
        for expected in (trace.DRAWING_TRACE, trace.BOTANICAL_TRACE, trace.DRAWING_ENVELOPE,
                         trace.BOTANICAL_ENVELOPE, trace.PAYLOAD):
            if expected.encode('ascii') in folded or bytes.fromhex(expected) in dex:
                raise ValueError('Receiver contains an expected digest')
    for section in sections:
        opening, reply = section.split('\n\n', 1)
        if (opening.encode() in dex) != sender or reply.encode() in dex:
            raise ValueError('Unexpected sample text in public DEX')


def prepare(output, home, sdk, *, sender_classpath=None, boundary_hashes=None):
    if boundary_hashes is not None and sender_classpath is not None:
        raise ValueError('The synthetic reader has no sender inputs')
    cp = classpath(home) + os.pathsep + str(ROOT / 'ime-core/build/tmp/kotlin-classes/debug')
    d8 = sdk / 'build-tools/36.0.0' / ('d8.bat' if os.name == 'nt' else 'd8')
    output.mkdir(parents=True, exist_ok=False)
    with tempfile.TemporaryDirectory(dir=output) as tmp:
        build = Path(tmp)
        generated = build / 'Rules.java'
        generated.write_text('\n'.join(rules()), encoding='utf-8')
        extra = []
        if sender_classpath is not None:
            source = build / 'Inputs.java'
            source.write_text('\n'.join(inputs(sender_classpath)), encoding='utf-8')
            extra.extend((source, HERE / 'PublicSender.java', HERE / 'CompactWriter.java'))
        if boundary_hashes is not None:
            boundary = build / 'BoundaryRules.java'
            values = ','.join(map(json.dumps, sorted(boundary_hashes)))
            boundary.write_text('final class BoundaryRules { static final String[] CARRIERS = {'
                                + values + '}; }', encoding='ascii')
            extra.extend((boundary, HERE / 'PublicBoundaries.java'))
        subprocess.run(['javac', '--release', '17', '-proc:none', '-encoding', 'UTF-8',
                        '-cp', cp, '-d', build, ROOT / 'tools/themed-verse/CompactSevenReview.java',
                        generated, HERE / 'PublicReceiver.java', HERE / 'PublicPredictor.java',
                        HERE / 'CompactIntervals.java', HERE / 'PublicIntervals.java', *extra], check=True, timeout=60)
        subprocess.run([d8, '--min-api', '26', '--lib', sdk / 'platforms/android-36/android.jar',
                        '--output', output, *sorted(build.glob('*.class'))], check=True, timeout=120)
    dex = (output / 'classes.dex').read_bytes()
    for name in ('drawing', 'botanical'):
        botanical = name == 'botanical'
        fixture = 'compact-botanical-v1.json' if botanical else 'compact-mandarin-context-v1.json'
        records = json.loads((HERE.parents[1] / 'fixtures' / fixture).read_bytes())
        raw = '\n\n'.join(item['text'] for item in records).encode()
        sections = trace.public_sections(raw, drawing=not botanical, botanical=botanical)
        verify_layout(dex, sections, sender_classpath is not None, synthetic=boundary_hashes is not None)
        if sender_classpath is None and boundary_hashes is None:
            (output / (name + '.txt')).write_bytes(raw)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--sender-classpath', help='Build the separate sender with the public JVM fixture checker')
    parser.add_argument('--gradle-home', type=Path, default=Path(os.environ.get('GRADLE_USER_HOME', Path.home()/'.gradle')))
    parser.add_argument('--sdk', type=Path, default=Path(os.environ.get('ANDROID_HOME', '.')))
    args = parser.parse_args()
    prepare(args.output.resolve(), args.gradle_home.resolve(), args.sdk.resolve(), sender_classpath=args.sender_classpath)
