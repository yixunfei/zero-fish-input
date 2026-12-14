"""Judge a public trial in separate JVMs or on two dedicated offline Android devices."""
import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from statistics import median
import hashlib
import json
import os
import re
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
from time import monotonic_ns
import unicodedata

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1]))
from reference.art.build_fresh import dependencies, check_reader, check_profile
from reference.replay import check_android, check_model, digest, stage_android, PROBE_TIMEOUT_SECONDS


def request(key, text, payload=None, mode=0):
    if (len(key) != 16 or not 0 < len(text) <= 16384
            or (payload is None and mode != 0)
            or (payload is not None and (not 1 <= len(payload) <= 156 or mode not in (0, 1, 2, 3)))):
        raise ValueError('Invalid trial request')
    fields = b'' if payload is None else bytes([mode, len(payload)]) + payload
    return key + fields + len(text).to_bytes(2, 'big') + text


class WorkspaceExpired(TimeoutError):
    pass


CAPACITY_LIMITS = {11: 'sections', 12: 'answer_tokens', 13: 'predictions',
                   14: 'block_steps', 15: 'tail_tokens'}


class TrialRejected(RuntimeError):
    def __init__(self, code, elapsed):
        self.code, self.elapsed = code, elapsed
        self.limit = CAPACITY_LIMITS.get(code)
        reason = f' ({self.limit})' if self.limit else ''
        super().__init__(f'Public trial exit {code}{reason} after {elapsed} ms')


def execute(command, data, cwd, expected=0):
    start = monotonic_ns()
    result = subprocess.run(command, cwd=cwd, input=data, capture_output=True, timeout=PROBE_TIMEOUT_SECONDS)
    elapsed = (monotonic_ns() - start) // 1_000_000
    timings, rows = {}, []
    for line in (result.stderr or b'').splitlines():
        timing = re.fullmatch(rb'trial-ms (prepare|seal|generate|selfcheck|recover) ([0-9]{1,8})', line)
        if line.startswith(b'trial-rows'):
            rows.append(line)
        if timing:
            timings[timing[1].decode()] = int(timing[2])
    if timings:
        print(json.dumps(dict(phase_ms=timings)), flush=True)
    if result.returncode and (result.stdout or rows):
        raise ValueError('Output on failed trial')
    if result.returncode == 5:
        print(json.dumps(dict(expired=1, elapsed_ms=elapsed)), flush=True)
        raise WorkspaceExpired(f'Workspace expired after {elapsed} ms without output')
    if result.returncode != expected:
        raise TrialRejected(result.returncode, elapsed)
    if expected:
        return b'', elapsed, None
    if len(result.stdout) > 32770:
        raise ValueError('Oversized trial result')
    raw = bytes.fromhex(result.stdout.decode('ascii'))
    exact = raw.hex().encode('ascii')
    if not 0 < len(raw) <= 16384 or result.stdout not in (exact+b'\n', exact+b'\r\n'):
        raise ValueError('Noncanonical trial result')
    if len(rows) != 1 or not re.fullmatch(rb'trial-rows [0-9a-f]{64}', rows[0]):
        raise ValueError('Missing or ambiguous public prediction evidence')
    return raw, elapsed, rows[0]


def workspace_flags(workspace, prefix, role):
    if prefix and not workspace:
        raise ValueError('Instruction reuse requires the timed workspace')
    if role != 'mismatch' and prefix in (role, 'both'):
        return ['--workspace-prefix']
    return ['--workspace'] if workspace else []


def run(args):
    root = args.build.resolve()
    model, probe = args.model.resolve(), args.probe.resolve()
    android = bool(args.apk)
    if android:
        if not args.sender or not args.reader or args.sender == args.reader:
            raise ValueError('Use distinct dedicated offline devices')
        for serial in (args.reader, args.sender):
            check_android(serial, probe, model)
    else:
        if args.sender or args.reader:
            raise ValueError('Pass the debug APK for Android trials')
        check_model(model)

    def artifact(folder):
        if android:
            return (folder / 'classes.dex').read_bytes()
        return b''.join(f.read_bytes() for f in sorted(folder.glob('*.class')))

    reader = artifact(root / 'reader')
    check_reader(reader, args.short, args.sectioned)
    check_profile(artifact(root / 'sender'), args.short, args.sectioned)
    if args.mismatch:
        check_reader(artifact(args.mismatch.resolve() / 'reader'), args.sectioned or not args.short)
    print(json.dumps(dict(reader_sha256=hashlib.sha256(reader).hexdigest(), probe=digest(probe),
                          android=android, workspace=args.workspace, short=args.short,
                          sectioned=args.sectioned, prefix=args.prefix)), flush=True)
    cp = dependencies() if not android else None

    def invoke(role, data, expected=0):
        # Only an explicit negative test can select the other reader. No fallback on failed receipt.
        location = root
        flags = workspace_flags(args.workspace, args.prefix, role)
        if role == 'mismatch':
            if not args.mismatch or expected != 2:
                raise ValueError('Unrequested reader')
            location, role = args.mismatch.resolve(), 'reader'
            if args.sectioned:
                # The other reader in this comparison uses the same short instruction.
                flags = workspace_flags(args.workspace, args.prefix, role)
        name = 'Fresh' + role.title()
        if android:
            serial = args.reader if role == 'reader' else args.sender
            art = (location / role / 'classes.dex', args.apk, None)
            with stage_android(serial, probe, model, art=art) as (_, adb, directory):
                cmd = f'cd {directory} && dalvikvm -Xmx512m -cp classes.dex:app.apk {name}'
                if flags:
                    cmd += ' ' + flags[0]
                return execute(adb + ['shell', '-T', cmd], data.hex().encode('ascii'), None, expected)
        command = ['java', '-Xmx512m', '-cp', str(location / role) + os.pathsep + cp, name, probe, model, *flags]
        with tempfile.TemporaryDirectory(dir=root) as cwd:
            return execute(command, data, cwd, expected)

    if args.group == 'phrases':
        from reference.art.phrases import verify
        verify()
    control = None
    if args.control:
        from functools import partial
        from reference.art.control import compare
        control = partial(compare, args.sender, probe, model, args.prefix in ('sender', 'both'))
    if args.series:
        run_series(invoke, args.reuse, args.group, args.skip_trials)
    elif args.pilot or args.section_check:
        run_pilot(invoke, args.size, args.reuse, args.group, args.skip_trials, control=control,
                  section_check=args.section_check)
    else:
        judge(invoke, args.scene or 0, args.size, args.negative, args.reuse, bool(args.mismatch), args.group, control)


def generate(invoke, scene, size, reuse, group='drawing', *, sample=None):
    from reference.art.trials import trial
    key, payload, source = sample if sample is not None else trial(scene, size, group)
    print(json.dumps(dict(attempt=1, scene=scene, size=size, reuse=reuse, group=group)), flush=True)
    carrier, send_ms, rows = invoke('sender', request(key, source, payload, 3 if reuse else 0))
    parts = carrier.decode().split('\n\n## ')
    if len(parts) != 8 or '\n\n## '.join(p.partition('\n\n')[0] for p in parts).encode() != source:
        raise ValueError('Opening changed')
    print(json.dumps(dict(generated=1, send_ms=send_ms, carrier_bytes=len(carrier))), flush=True)
    return key, payload, source, carrier, send_ms, rows


def receive(invoke, key, payload, carrier, send_ms, sent_rows):
    output, read_ms, replayed_rows = invoke('reader', request(key, carrier))
    if output != payload:
        raise ValueError('Fresh public receipt mismatch')
    if sent_rows != replayed_rows:
        raise ValueError('Independent public prediction tables diverged')
    print(json.dumps(dict(delivered=1, same_rows=True, read_ms=read_ms, within_screen=max(send_ms, read_ms) <= 100_000)),
          flush=True)
    return read_ms


def judge(invoke, scene, size, negative, reuse=False, mismatch=False, group='drawing', control=None):
    key, payload, source, carrier, send_ms, rows = generate(invoke, scene, size, reuse, group)
    if control:
        # Reuse the now idle sender device. The ordinary probe sees no key, payload or reference rows.
        with ThreadPoolExecutor(max_workers=1) as worker:
            comparison = worker.submit(control, scene, source, carrier)
            receive(invoke, key, payload, carrier, send_ms, rows)
            print(json.dumps(dict(comparison=comparison.result())), flush=True)
    else:
        receive(invoke, key, payload, carrier, send_ms, rows)
    if mismatch:
        invoke('mismatch', request(key, carrier), 2)
        print(json.dumps(dict(profile_rejected=1)), flush=True)
    if negative:
        for mode, code in [(1, 13), (2, 3)]:
            invoke('sender', request(key, source, payload, mode), code)
        for index, (bad_key, damaged) in enumerate(mutations(key, carrier), 1):
            invoke('reader', request(bad_key, damaged), 2)
            print(json.dumps(dict(rejected_case=index)), flush=True)
        print(json.dumps(dict(rejected=4, cancelled=1, limited=1)), flush=True)
        check_edits(invoke, key, carrier)


def check_edits(invoke, key, carrier):
    """Simulate text edits locally. Count an unchanged transform only as byte equality."""
    text = carrier.decode()
    sections = text.split('\n\n## ')
    if len(sections) != 8:
        raise ValueError('Incomplete public document')
    sections[1], sections[2] = sections[2], sections[1]
    changes = {
        'nfc': unicodedata.normalize('NFC', text),
        'nfkc': unicodedata.normalize('NFKC', text),
        'fold_breaks': text.replace('\n\n', '\n'),
        'strip_tail': text[:-1],
        'swap_sections': '\n\n## '.join(sections),
    }
    for edit, value in changes.items():
        changed = value.encode() != carrier
        if changed:
            invoke('reader', request(key, value.encode()), 2)
        print(json.dumps(dict(edit=edit, result='rejected' if changed else 'unchanged')), flush=True)


def run_pilot(invoke, size, reuse, group='drawing', first_scene=0, *, control=None, section_check=False):
    # A device hosts at most one worker. The next send may overlap one independent receipt.
    from reference.art.trials import trial
    results = []

    def collect(pending):
        if pending is None:
            return
        record, future = pending
        record['status'] = 'receipt_failed'
        record['read_ms'] = future.result()
        record['status'] = 'delivered'
        if not control:
            print(json.dumps(record), flush=True)

    pending = None
    try:
        with ThreadPoolExecutor(max_workers=1) as reader:
            for scene in ((0, 1, 5, 11) if section_check else range(first_scene, 12)):
                if pending and pending[1].done():
                    collect(pending)
                    pending = None
                record = dict(scene=scene, status='error')
                results.append(record)
                # Keep the same openings even if the encoder runs out of capacity.
                sample = trial(scene, size, group) if control else None
                carrier = None
                try:
                    options = {'sample': sample} if control else {}
                    key, payload, _, carrier, elapsed, rows = generate(invoke, scene, size, reuse, group, **options)
                except TrialRejected as failure:
                    if failure.limit:
                        reason = 'capacity'
                        record['limit'] = failure.limit
                    else:
                        reason = {2: 'invalid', 4: 'capacity', 6: 'no_choices', 7: 'early_stop',
                                  8: 'incomplete_sections'}.get(failure.code)
                    if not reason:
                        raise
                    record.update(status=reason, send_ms=failure.elapsed)
                except WorkspaceExpired:
                    record.update(status='expired')
                else:
                    record.update(status='generated', carrier_bytes=len(carrier), send_ms=elapsed)
                    collect(pending)
                    pending = record, reader.submit(receive, invoke, key, payload, carrier, elapsed, rows)
                    if not control:
                        continue
                if control:
                    comparison = control(scene, sample[2], carrier)
                    collect(pending)
                    pending = None
                    record['comparison'] = comparison
                print(json.dumps(record), flush=True)
            collect(pending)
    finally:
        try:
            # The worker has joined. A concurrent send failure must not hide a
            # completed receipt or call it a second time after a reader failure.
            if pending and pending[0]['status'] == 'generated':
                collect(pending)
        finally:
            report = dict(group=group, size=size, first_scene=first_scene, cases=results, **summary(results))
            if section_check:
                report['section_check'] = True
            if control:
                from reference.art.control import summarize
                report['controls'] = summarize(results)
            print(json.dumps(report), flush=True)
    return report


def summary(results):
    delivered = [row for row in results if row['status'] == 'delivered']
    generated = sum('carrier_bytes' in row for row in results)
    report = dict(attempted=len(results), generated=generated, delivered=len(delivered),
                  recovery=len(delivered) / generated if generated else None,
                  outcomes=dict(Counter(row['status'] for row in results)))
    report['capacity_limits'] = dict(Counter(row.get('limit', 'unspecified') for row in results
                                             if row['status'] == 'capacity'))
    for field in ('send_ms', 'read_ms'):
        samples = sorted(row[field] for row in delivered)
        if samples:
            # Nearest rank. In groups of twelve the maximum is the P95.
            report[field] = dict(median=median(samples), p95=samples[(95 * len(samples) - 1) // 100])
    return report


def run_series(invoke, reuse, group, skip=0):
    """Two independent passes per size. Never retry a scene to replace a failure."""
    sizes = (1, 12, 25)
    results = []
    stop = None
    if not 0 <= skip < 72:
        raise ValueError('Invalid public series offset')
    remaining_skip = skip
    for size in sizes:
        for repeat in (1, 2):
            if remaining_skip >= 12:
                remaining_skip -= 12
                continue
            print(json.dumps(dict(size=size, repeat=repeat, first_scene=remaining_skip)), flush=True)
            batch = run_pilot(invoke, size, reuse, group, remaining_skip)
            remaining_skip = 0
            results.extend(dict(row, size=size, repeat=repeat) for row in batch['cases'])
            if batch['outcomes'].get('expired'):
                stop = 'expired'
            elif not batch['delivered']:
                stop = 'no_delivery'
            elif max(batch[field]['p95'] for field in ('send_ms', 'read_ms')) > 100_000:
                stop = 'time_screen'
            if stop:
                break
        if stop:
            break
    per_size = {n: summary([row for row in results if row['size'] == n]) for n in sizes}
    report = dict(group=group, planned=72, skipped=skip, stop=stop, by_size=per_size, **summary(results))
    print(json.dumps(report), flush=True)
    return report


def mutations(key, carrier):
    yield secrets.token_bytes(16), carrier
    yield key, carrier.replace(b'## ', b'## ' + '新'.encode(), 1)
    at = carrier.index(b'\n\n') + 2
    yield key, carrier[:at] + '改'.encode() + carrier[at:]
    yield key, carrier + '。'.encode()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('model', 'probe', 'build', 'apk'):
        parser.add_argument('--' + name, type=Path, required=name != 'apk')
    parser.add_argument('--sender')
    parser.add_argument('--reader')
    parser.add_argument('--scene', type=int, choices=range(12))
    parser.add_argument('--size', type=int, choices=range(1, 157), metavar='BYTES')
    parser.add_argument('--mismatch', type=Path, help='After successful delivery, test rejection in this other build')
    parser.add_argument('--short', action='store_true', help='Require the dedicated short prompt build')
    parser.add_argument('--sectioned', action='store_true', help='Require the short public section allocation build')
    parser.add_argument('--group', choices=('drawing', 'brief', 'phrases'), default='drawing')
    parser.add_argument('--reuse', action='store_true', help='Reuse current public prediction rows for sender self-check only')
    parser.add_argument('--prefix', choices=('sender', 'reader', 'both'),
                        help='Retain only the fixed short instruction within the selected processes')
    parser.add_argument('--workspace', action='store_true', help='Enforce the IME operation gate in the public processes')
    parser.add_argument('--control', action='store_true', help='Compare ordinary replies to this public trial')
    parser.add_argument('--negative', action='store_true')
    batch = parser.add_mutually_exclusive_group()
    batch.add_argument('--pilot', action='store_true', help='Run one independent attempt in each of 12 scenes')
    batch.add_argument('--section-check', action='store_true', help='Run the four previously unsuccessful brief scenes')
    batch.add_argument('--series', action='store_true', help='Run two passes at each of 1, 12 and 25 bytes')
    parser.add_argument('--skip-trials', type=int, default=0, metavar='N',
                        help='Skip the first N scheduled slots after an infrastructure interruption')
    args = parser.parse_args()
    if args.series and args.size is not None:
        parser.error('--series sets its own payload sizes')
    if args.skip_trials and (not (args.series or args.pilot) or not 0 < args.skip_trials < (72 if args.series else 12)):
        parser.error('Use --skip-trials with --pilot (1 through 11) or --series (1 through 71)')
    if args.size is None:
        args.size = 25
    if args.control and (args.series or not (args.apk and args.workspace and args.short)):
        parser.error('Use --control for one short timed Android document or --pilot')
    if args.sectioned and not (args.workspace and args.short):
        parser.error('Use --sectioned only with --workspace and --short')
    if args.prefix and not (args.workspace and args.short):
        parser.error('Use --prefix only with --workspace and --short')
    if args.section_check and (args.group != 'brief' or args.size != 25 or args.control or not args.short):
        parser.error('Use --section-check with --short --group brief --size 25 and no control')
    if (args.pilot or args.series or args.section_check) and (not args.apk or not args.workspace or args.negative or
                                      args.mismatch or args.scene is not None):
        parser.error('Batch trials require two Android devices, --workspace and no single-case options')
    run(args)
