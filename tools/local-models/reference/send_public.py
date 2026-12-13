"""Regenerate one fixed public Qwen3 vector and replay it in a fresh model process."""

import argparse
import json
from pathlib import Path
import sys
from time import monotonic_ns

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
import brief_drawing_reference as brief
import compact_answer_reference as compact
import context_question_reference as context
import context_trace as trace
from reference import replay


def fixture(classpath, botanical):
    """Recover the fixed public sender inputs before starting the model."""
    name = 'compact-botanical-v1.json' if botanical else 'compact-mandarin-context-v1.json'
    records = json.loads((HERE.parent / 'fixtures' / name).read_bytes())
    recovered = {}

    def derive(salt):
        recovered['salt'] = salt
        return replay.oracle(classpath, 'derive', salt, drawing=True)

    def authenticate(data):
        recovered['binding'], recovered['wire'] = data[:32], data[32:]
        return replay.oracle(classpath, 'check', data, drawing=True)

    trace.verify(records, derive, authenticate, drawing=not botanical, botanical=botanical)
    openings = tuple(item['text'].partition('\n\n')[0] for item in records)
    return openings, recovered['salt'], recovered['binding'], recovered['wire']


class PublicSender(context.PublicSender):
    def __init__(self, session, botanical):
        rule = brief if botanical else context
        super().__init__(session, rule.header, rule.source_guard)
        self.observed = {}

    def predict(self, prefix):
        row = super().predict(prefix)
        if self.observed.setdefault(prefix, row) != row:
            raise ValueError('Unstable public sender prediction')
        return row


def regenerate(session, classpath, botanical, openings, salt, binding, wire):
    profile = brief.PROFILE if botanical else compact.CONTEXT_PROFILE
    context.cues(openings)
    sender = PublicSender(session, botanical)

    def seal(actual):
        if actual != binding:
            raise ValueError('Changed public sender binding')
        return wire

    def derive(value):
        return replay.oracle(classpath, 'derive', value, drawing=True)

    document = compact._encode(openings, sender, profile, salt, derive, seal)
    return document.encode(), sender.observed


def check_observed(observed, records):
    # The rolling writer can leave a section at punctuation without predicting an extra token.
    expected = trace.RecordedPath(records).predictions
    last = {tuple(item['prefix']) + tuple(item['body']) for item in records}

    def canonical(row):
        return None if row is None else tuple(map(tuple, row))

    if (not expected.keys() - last <= observed.keys() <= expected.keys()
            or any(canonical(expected[key]) != canonical(row) for key, row in observed.items())):
        raise ValueError('Public sender and receiver disagree')


def run_pair(command, classpath, botanical):
    inputs = fixture(classpath, botanical)
    start = monotonic_ns()
    with replay.open_probe(command) as writer:
        raw, observed = regenerate(writer, classpath, botanical, *inputs)
    sent = monotonic_ns()
    visible = trace.public_sections(raw, drawing=not botanical, botanical=botanical)
    print(f'Generated {len(raw)} public bytes in {(sent-start)//1_000_000} ms', file=sys.stderr, flush=True)
    with replay.open_probe(command) as reader:
        records = replay.collect(reader, visible, botanical=botanical)
    report = replay.verify(records, classpath, drawing=not botanical, botanical=botanical)
    check_observed(observed, records)
    return dict(sender_rows=len(observed), sender_ms=(sent-start)//1_000_000,
                receiver_ms=(monotonic_ns()-sent)//1_000_000, **report)


def check(probe, model, classpath, botanical, serial=None):
    if serial is not None:
        with replay.stage_android(serial, probe, model) as (abi, adb, directory):
            cmd = adb + ['shell', '-T', directory + '/probe', directory + '/public.gguf']
            return dict(abi=abi, **run_pair(cmd, classpath, botanical))
    if model.stat().st_size != 396705472 or replay.digest(model) != replay.MODEL:
        raise ValueError('Expected the reviewed public model')
    return dict(abi='host', **run_pair([probe.resolve(), model.resolve()], classpath, botanical))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--profile', choices=('drawing', 'botanical'), required=True)
    parser.add_argument('--model', type=Path, required=True)
    parser.add_argument('--probe', type=Path, required=True)
    parser.add_argument('--classpath', required=True)
    parser.add_argument('--serial', help='Run inference on a dedicated offline Android device')
    args = parser.parse_args()
    print(json.dumps(check(args.probe, args.model, args.classpath, args.profile == 'botanical', args.serial)))
