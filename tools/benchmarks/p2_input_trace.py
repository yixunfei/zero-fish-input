"""Summarize Java/Android wall and thread CPU spans from the public input replay."""

import argparse
import json
import re
import struct
from collections import defaultdict
from pathlib import Path

from emulator_p0 import require
from p2_input import distribution


def component(owner, method, signature):
    if owner.endswith('.NativeRimeBridge') and method.startswith('native'):
        return 'engine_native'
    if owner.endswith('.RimeInputEngine') and method in ('handle', 'selectCandidate', 'changePage'):
        return 'engine_with_native'
    if owner == 'com.android.internal.view.InputConnectionWrapper':
        if method == 'getTextBeforeCursor':
            return 'binder_lookup'
        if method in ('setComposingText', 'commitText', 'deleteSurroundingText'):
            return 'binder_edit_send'
    if owner == 'dev.zeroinput.ime.input.AndroidEditorConnection' and method == 'deleteBeforeCursor':
        return 'editor_delete'
    if owner.endswith('.UnicodeDeletionBoundary') and method in ('precedingLength', 'prefersEditorDelete'):
        return 'grapheme'
    if owner.endswith('.ZeroInputView') and method == 'renderSession':
        return 'view_bind'
    if owner == 'android.view.ViewRootImpl' and method in ('performMeasure', 'performLayout', 'performDraw'):
        return {'performMeasure': 'measure', 'performLayout': 'layout', 'performDraw': 'draw'}[method]
    return None


def parse(data, classify=component, thread='main'):
    header, marker, binary = data.partition(b'*end\n')
    require(marker and b'data-file-overflow=false' in header, 'Incomplete or truncated trace')
    meta, threads = header.split(b'*threads\n', 1)
    thread_rows, method_rows = threads.split(b'*methods\n', 1)
    thread_id = int(re.search(rb'(?m)^(\d+)[ \t]+' + re.escape(thread.encode()) + rb'$', thread_rows)[1])
    magic, version, offset = struct.unpack_from('<4sHH', binary)
    require(magic == b'SLOW' and version in (2, 3), 'Unrecognized ART trace')
    dual = b'clock=dual' in meta
    require(dual or b'clock=wall' in meta, 'Wall timing is required')
    codec = '<HIII' if dual else '<HII'
    size = struct.calcsize(codec)
    require(len(binary) >= offset and (len(binary) - offset) % size == 0, 'Incomplete method records')
    methods = {}
    for row in method_rows.decode('utf-8').splitlines():
        fields = row.split('\t', 3)
        category = classify(fields[1].replace('/', '.'), fields[2], fields[3].split('\t', 1)[0])
        if category:
            methods[int(fields[0], 16)] = category
    active = []
    wall_samples, cpu_samples = defaultdict(list), defaultdict(list)
    for tid, event, ticks, *additional in struct.iter_unpack(codec, memoryview(binary)[offset:]):
        identifier = event & ~3
        if tid != thread_id or identifier not in methods:
            continue
        kind = methods[identifier]
        wall = additional[0] if dual else ticks
        action = event & 3
        if action == 0:
            active.append((identifier, wall, ticks))
        elif active and active[-1][0] == identifier:
            _, start, start_cpu = active.pop()
            wall_samples[kind].append(wall - start)
            if dual:
                cpu_samples[kind].append(ticks - start_cpu)
    return {'wall_us': wall_samples, 'thread_cpu_us': cpu_samples}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('traces', type=Path, nargs='+')
    args = parser.parse_args()
    result = {path.name: {clock: {name: {'samples': samples, 'sum': sum(samples), **distribution(samples)}
                                for name, samples in groups.items()}
                         for clock, groups in parse(path.read_bytes()).items()} for path in args.traces}
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()
