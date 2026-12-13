"""Build an isolated test DEX. Only fixed profile rules and public check digests are compiled."""
import argparse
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


def rules():
    # No sender paths, probability rows, model outputs, salts, or lengths from the sample.
    entries = dict(MODEL=MODEL, SYSTEM=context.SYSTEM, USER=context.USER, ASSISTANT=context.ASSISTANT,
                   DRAWING=context.STYLE, BOTANICAL=brief.STYLE, PROSE=mandarin.PROSE.pattern,
                   MEDIA=mandarin.MEDIA.pattern, SENTENCES=context.SENTENCES.pattern,
                   PAYLOAD=trace.PAYLOAD)
    for name in ('DRAWING', 'BOTANICAL'):
        for kind in ('CARRIER', 'PROFILE', 'TRACE', 'ENVELOPE'):
            key = name + '_' + kind
            entries[key] = getattr(trace, key)
    yield 'final class Rules {'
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


def prepare(output, home, sdk):
    cp = classpath(home) + os.pathsep + str(ROOT / 'ime-core/build/tmp/kotlin-classes/debug')
    d8 = sdk / 'build-tools/36.0.0' / ('d8.bat' if os.name == 'nt' else 'd8')
    output.mkdir(parents=True, exist_ok=False)
    with tempfile.TemporaryDirectory(dir=output) as tmp:
        build = Path(tmp)
        generated = build / 'Rules.java'
        generated.write_text('\n'.join(rules()), encoding='utf-8')
        subprocess.run(['javac', '--release', '17', '-proc:none', '-encoding', 'UTF-8',
                        '-cp', cp, '-d', build, ROOT / 'tools/themed-verse/CompactSevenReview.java',
                        generated, HERE / 'PublicReceiver.java', HERE / 'PublicPredictor.java',
                        HERE / 'PublicIntervals.java'], check=True, timeout=60)
        subprocess.run([d8, '--min-api', '26', '--lib', sdk / 'platforms/android-36/android.jar',
                        '--output', output, *sorted(build.glob('*.class'))], check=True, timeout=120)
    for name in ('drawing', 'botanical'):
        botanical = name == 'botanical'
        fixture = 'compact-botanical-v1.json' if botanical else 'compact-mandarin-context-v1.json'
        records = json.loads((HERE.parents[1] / 'fixtures' / fixture).read_bytes())
        raw = '\n\n'.join(item['text'] for item in records).encode()
        trace.public_sections(raw, drawing=not botanical, botanical=botanical)
        (output / (name + '.txt')).write_bytes(raw)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    parser.add_argument('--gradle-home', type=Path, default=Path(os.environ.get('GRADLE_USER_HOME', Path.home()/'.gradle')))
    parser.add_argument('--sdk', type=Path, default=Path(os.environ.get('ANDROID_HOME', '.')))
    args = parser.parse_args()
    prepare(args.output.resolve(), args.gradle_home.resolve(), args.sdk.resolve())
