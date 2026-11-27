"""Validate the recorded emulator P0 samples and export a portable data file."""
import argparse
import json
import math
import statistics
from pathlib import Path


def distribution(values):
    ordered = sorted(values)

    def quantile(q):
        return ordered[math.ceil(q * len(ordered)) - 1]

    return {'n': len(ordered), 'min': ordered[0], 'p25': quantile(.25),
            'median': statistics.median(ordered), 'p75': quantile(.75),
            'p95': quantile(.95), 'p99': quantile(.99), 'max': ordered[-1]}


def collect(root):
    hashes = None
    data = {}
    summary = {}
    for stage in ('deployment', 'entrances', 'inputs', 'engine', 'memory'):
        rows = [json.loads(line) for line in (root / (stage + '.jsonl')).read_text().splitlines()]
        header, *samples, end = rows
        if header['stage'] != stage or end != {'complete': True}:
            raise ValueError('Incomplete stage: ' + stage)
        if hashes is not None and hashes != header['sha256']:
            raise ValueError('Benchmark APKs changed')
        hashes = header['sha256']
        for sample in samples:
            data.setdefault(sample['case'], []).append({k: v for k, v in sample.items() if k != 'case'})
    expected = {'fresh_install': 5, 'memory_settings': 5, 'memory_ai': 5, 'memory_keyboard': 5,
                'memory_hidden_5min': 1, 'frame': 1, 'dispatch': 1, 'editor': 1,
                'latency': 1, 'strict': 1, 'layout': 1}
    for name in ('ai', 'settings'):
        for mode in ('cold', 'hot'):
            expected[f'{name}_{mode}'] = 20
    for name in ('chinese', 'english'):
        for mode in ('cold_select', 'hot_reopen'):
            expected[f'{name}_{mode}'] = 20
    if {k: len(v) for k, v in data.items()} != expected:
        raise ValueError('Incomplete scenario counts')
    for name, rows in data.items():
        first = rows[0]
        if 'trial' in first and [v['trial'] for v in rows] != list(range(1, len(rows) + 1)):
            raise ValueError('Missing or duplicate trial: ' + name)
        if 'values' in first:
            values = first['values']
            if len(values) != 1140 or min(values) < 0:
                raise ValueError('Invalid key samples: ' + name)
            summary[name] = {'unit': 'us', **distribution(values)}
        elif 'ms' in first:
            summary[name] = {'unit': 'ms', **distribution([v['ms'] for v in rows])}
        elif 'pss_kib' in first:
            summary[name] = {'unit': 'KiB PSS', **distribution([v['pss_kib'] for v in rows])}
        else:
            summary[name] = first
    packages = {}
    for variant in ('full', 'lite'):
        size = json.loads((root / f'size-{variant}.json').read_text())
        packages[variant] = {k: size[k] for k in ('bytes', 'abis', 'sha256', 'targetBytes', 'targetMet',
                                                   'zipOverheadBytes', 'components')}
    return {'measured_apks_sha256': hashes, 'arm64_release': packages, 'summary': summary, 'samples': data}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    result = collect(args.directory)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, separators=(',', ':')) + '\n', encoding='utf-8')
    print(json.dumps(result['summary'], indent=2))
