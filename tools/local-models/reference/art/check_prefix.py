"""Compare cold and prefix-only public prediction in fresh, pinned CPU probes."""
import argparse
from contextlib import nullcontext
import json
from pathlib import Path
import subprocess
import sys
from time import monotonic_ns

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from reference.art import trials
from reference.art.prepare import SHORT_STYLE
from reference.replay import HostReplay, Probe, check_model, context, digest, open_probe, stage_android


# Public scene 3, stamp 1000, fixed suffix lengths 1 through 8, reference CPU build.
REFERENCE_SHA256 = '155460559d3a2f6cdf6d53879e43461fee1be7917e3a401e1f1debdfb77ff79d'


def tokens(values):
    return ' '.join(map(str, values))


def fixed_instruction(probe):
    return (*probe.trusted(context.SYSTEM), *probe.tokenize(SHORT_STYLE), *probe.trusted(context.USER))


def headers(probe, scene, group):
    instruction = fixed_instruction(probe)
    assistant = probe.trusted(context.ASSISTANT)
    cues = context.cues(trials.openings(scene, 1000, group).split('\n\n'))
    return instruction, [(*instruction, *probe.tokenize(cue), *assistant) for cue in cues.values()]


def activate(probe, instruction):
    if not 0 < len(instruction) <= 32 or probe.request('F ' + tokens(instruction)) != [str(len(instruction))]:
        raise ValueError('Fixed instruction not acknowledged')


def measure(command, scene, cached, batch):
    with open_probe(command, HostReplay) as probe:
        instruction, inputs = headers(probe, scene, 'brief')
        # Cross a batch boundary and alternate the suffix lengths. This also tests
        # truncating the previous section back to precisely the instruction.
        suffix = probe.tokenize('可以先观察周围环境，再根据实际需要调整位置。')
        if len(suffix) < 8 or len(inputs) != 8:
            raise ValueError('Invalid public comparison inputs')
        if cached:
            activate(probe, instruction)
        results = []
        started = monotonic_ns()
        for index, header in enumerate(inputs):
            path = (*header, *suffix[:1 + index])
            if batch:
                rows = probe.replay_rows(len(header) - 1, path)
            else:
                rows = [probe.raw_prediction(path[:end]) for end in range(len(header), len(path) + 1)]
            for row in rows:
                context.validate_row(row)
            results.append(rows)
        elapsed = (monotonic_ns() - started) // 1_000_000
        fingerprint = probe.raw_digest() if batch else None
    return results, elapsed, fingerprint


def verify_rejections(command):
    # Each invalid request must terminate before producing any prediction.
    cases = (('F ' + tokens([1] * 33), b''), ('F 1\nF 1', b'OK 1'),
             ('F 1\nP 2 3', b'OK 1'), ('F 1\nB batch32 0 1 2', b'OK 1'))
    for data, expected in cases:
        result = subprocess.run(command, input=(data + '\n').encode('ascii'), capture_output=True, timeout=60)
        if result.returncode != 8 or result.stdout.strip() != expected:
            raise ValueError('Invalid prefix command was not rejected')
    return len(cases)


def compare(command, scene):
    with open_probe(command, Probe) as probe:
        instruction, _ = headers(probe, scene, 'brief')
        counts = [[sum(map(len, headers(probe, i, group)[1])) for i in range(len(trials.SCENES))]
                  for group in ('drawing', 'brief')]
    if any(b >= a for a, b in zip(*counts)):
        raise ValueError('The visible questions did not shorten every prompt set')
    reference = None
    times = {}
    fingerprint = None
    # Reverse order for the second pair. Each pass starts a new model process.
    for batch, cached in ((False, False), (False, True), (True, True), (True, False)):
        rows, elapsed, measured = measure(command, scene, cached, batch)
        if batch:
            if fingerprint is not None and fingerprint != measured:
                raise ValueError('Public replay input or prediction changed between passes')
            if scene == 3 and measured != REFERENCE_SHA256:
                raise ValueError('Public replay does not match the reference CPU vector')
            fingerprint = measured
        if reference is None:
            reference = rows
        elif rows != reference:
            raise ValueError('Raw public prediction divergence')
        times[('batch' if batch else 'step') + ('_prefix' if cached else '_cold')] = elapsed
    return dict(scene=scene, raw_sha256=fingerprint, pinned=scene == 3,
                instruction=len(instruction), saved=7 * len(instruction),
                drawing_tokens=counts[0], brief_tokens=counts[1],
                identical_rows=sum(map(len, reference)), elapsed_ms=times, rejected=verify_rejections(command))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial')
    parser.add_argument('--probe', required=True, type=Path)
    parser.add_argument('--model', required=True, type=Path)
    parser.add_argument('--scene', type=int, default=3, choices=range(len(trials.SCENES)))
    args = parser.parse_args()
    check_model(args.model)
    device = stage_android(args.serial, args.probe, args.model) if args.serial else nullcontext()
    with device as target:
        if target:
            abi, adb, directory = target
            cmd = adb + ['shell', '-T', directory + '/probe', directory + '/public.gguf']
        else:
            abi, cmd = 'host', [str(args.probe.resolve()), str(args.model.resolve())]
        report = compare(cmd, args.scene)
    print(json.dumps(dict(abi=abi, probe=digest(args.probe), **report)))
