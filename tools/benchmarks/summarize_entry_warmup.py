"""Validate P1 entry measurements and compare them with the archived P0 run."""
import argparse
import json
from pathlib import Path

from emulator_p0 import APP, require
from summarize_p0 import distribution

ENTRIES = ('direct', 'settings', 'ai')
ENDPOINTS = ('key_ms', 'candidate_ms', 'commit_ms')


def read_stage(path):
    header, *rows, end = [json.loads(line) for line in path.read_text(encoding='utf-8').splitlines()]
    require(end == {'complete': True}, f'Incomplete benchmark: {path.name}')
    return header, rows


def summarize_first_use(rows):
    summary = {}
    for entry in ENTRIES:
        samples = [row for row in rows if row['case'] == entry]
        trials = [row['trial'] for row in samples]
        require(len(samples) >= 5 and trials == list(range(1, len(samples) + 1)), f'Incomplete {entry}')
        summary[entry] = {endpoint: distribution([row[endpoint] for row in samples]) for endpoint in ENDPOINTS}
    require(sum(case['key_ms']['n'] for case in summary.values()) == len(rows), 'Unexpected first-use case')
    return summary


def summarize_p1(root, app_hash):
    samples = {}
    hashes = None
    summary = {}
    for stage in ('entrances', 'inputs', 'memory', 'engine'):
        header, rows = read_stage(root / f'{stage}.jsonl')
        require(header['stage'] == stage and header['sha256'][APP] == app_hash, f'Wrong APK or stage: {stage}')
        require(hashes is None or hashes == header['sha256'], 'APK changed between P1 stages')
        hashes = header['sha256']
        for row in rows:
            samples.setdefault(row['case'], []).append({k: v for k, v in row.items() if k != 'case'})
    for case, rows in samples.items():
        if 'values' in rows[0]:
            require(len(rows) == 1 and len(rows[0]['values']) == 1140, f'Incomplete keys: {case}')
            summary[case] = {'unit': 'us', **distribution(rows[0]['values'])}
        elif 'ms' in rows[0] or 'pss_kib' in rows[0]:
            is_memory = 'pss_kib' in rows[0]
            expected = (1 if case == 'memory_hidden_5min' else 5) if is_memory else 20
            require(len(rows) == expected, f'Incomplete samples: {case}')
            if expected > 1:
                require([row['trial'] for row in rows] == list(range(1, expected + 1)), f'Unordered trials: {case}')
            field = 'pss_kib' if is_memory else 'ms'
            summary[case] = {'unit': 'KiB PSS' if is_memory else 'ms', **distribution([row[field] for row in rows])}
        else:
            require(len(rows) == 1, f'Duplicate component: {case}')
            summary[case] = rows[0]
    return {'measured_apks_sha256': hashes, 'summary': summary, 'samples': samples}


def compare(root, p0):
    first_use = {}
    for phase in ('before', 'after'):
        header, samples = read_stage(root / phase / 'first-chinese.jsonl')
        first_use[phase] = {'sha256': header['sha256'], 'samples': samples, 'summary': summarize_first_use(samples)}
    before = first_use['before']['sha256']
    after = first_use['after']['sha256']
    require(before[APP] == p0['measured_apks_sha256'][APP], 'First-use baseline differs from P0 APK')
    require({k: v for k, v in before.items() if k != APP} == {k: v for k, v in after.items() if k != APP},
            'First-use fixture changed')
    measured = summarize_p1(root / 'after', after[APP])
    require(measured['summary'].keys() == p0['summary'].keys() - {'fresh_install'}, 'P0/P1 scenarios differ')
    return {'first_use': first_use, 'after': measured}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('p0', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    data = compare(args.directory, json.loads(args.p0.read_text(encoding='utf-8')))
    with args.output.open('x', encoding='utf-8') as stream:
        stream.write(json.dumps(data, separators=(',', ':')) + '\n')
