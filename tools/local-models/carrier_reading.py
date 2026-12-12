"""Prepare and assess blinded human readings of matched public Mandarin documents."""

import argparse
from hashlib import sha256
import json
from pathlib import Path
import secrets
from statistics import median

import carrier_corpus_audit as audit
from authored_source_corpus import bounded_file, canonical_json, read_json


VERSION = 1
DIMENSIONS = ('naturalness', 'relevance')
ISSUES = ('事实', '否定', '对象', '数量', '时间', '人名', '链接', '引用', '意图', '无依据', '重复', '跑题')
HEADER = '篇号\t自然度\t切题度\t问题'
EMPTY = ('-', '-', '-')
GUIDE = """请独立阅读每篇文字，在 ratings.tsv 中按篇号记录感受。每篇都可以单独评分。
每个以 ## 开头的小节中，标题下的第一段是原文，空行之后是续写。有的小节只保留了原文。
请看续写是否自然、是否回应原文，特别留意说法与原文相反或平白多出的要求。

自然度和切题度各填 1 到 5 分。1 分表示很生硬或完全跑题，3 分表示基本通顺或部分切题，5 分表示自然或紧扣原意。
问题一栏没有发现问题时填“无”。发现问题时填小节序号和类别，例如“2-数量”，多处用空格分开，例如“1-否定 3-无依据”。
可选类别为""" + '、'.join(ISSUES) + """。小节从 1 开始计数，只有原文的小节也计入序号。
没读完的篇目请保留三个短横线。只改评分和问题，保留篇号、制表符和 UTF-8 编码，不填写个人信息。
"""


def checked_cohort(folder):
    manifest = folder / 'manifest.json'
    data, digest = audit.corpus(manifest)
    locked, plan_digest = read_json(folder / 'threshold-plan.json')
    actual = audit.plan(manifest, folder / 'calibration')
    fields = ('thresholds', 'selected_detector', 'calibration_openings', 'calibration_sources',
              'manifest_sha256', 'profile', 'layout')
    if any(actual.get(k) != locked.get(k) for k in fields):
        raise ValueError('Calibration does not match the frozen plan')
    # Confirm source separation, file digests, opening identity and control lengths before handing out text.
    measured = audit.evaluate(manifest, folder / 'holdout', locked)
    if measured['manifest_sha256'] != digest:
        raise ValueError('The manifest changed during verification')
    layout = data.get('layout', audit.WINDOW_LAYOUT)
    sections = len(audit.audit_partition(layout, data.get('part_bytes')))
    binding = {'version': VERSION, 'manifest_sha256': digest, 'plan_sha256': plan_digest,
               'profile': data['profile'], 'section_count': sections}
    return data['cases'], binding


def documents(cases, nonce):
    if not isinstance(nonce, str) or not audit.SHA256_HEX.fullmatch(nonce):
        raise ValueError('Invalid reading packet')
    items = {}
    for case in cases:
        for role in audit.ROLES:
            name = 'R' + sha256(bytes.fromhex(nonce + case[role]['sha256'])).hexdigest()[:20]
            if name in items:
                raise ValueError('Duplicate reading label')
            items[name] = (case, role)
    return dict(sorted(items.items()))


def prepare(folder, destination):
    cases, binding = checked_cohort(folder)
    nonce = secrets.token_hex(32)
    items = documents(cases, nonce)
    destination.mkdir()
    packet = destination / 'reading'
    packet.mkdir()
    for name, (case, role) in items.items():
        text = audit.read_surface(folder / case['split'], case[role])
        (packet / (name + '.txt')).write_bytes(text.encode())
    (packet / 'instructions.txt').write_bytes(GUIDE.encode())
    (packet / 'ratings.tsv').write_bytes((HEADER + '\n' + ''.join(name + '\t-\t-\t-\n' for name in items)).encode())
    (destination / 'private.json').write_bytes(canonical_json({**binding, 'nonce': nonce}))


def rating(fields, section_count):
    if tuple(fields) == EMPTY:
        return None
    if len(fields) != 3 or any(value not in ('1', '2', '3', '4', '5') for value in fields[:2]):
        raise ValueError('Expected two complete ratings or one pending document')
    issues = fields[2].split()
    valid = {f'{index}-{issue}' for index in range(1, section_count + 1) for issue in ISSUES}
    if issues == ['无']:
        issues = []
    elif not issues or len(set(issues)) != len(issues) or not set(issues) <= valid:
        raise ValueError('Expected explicit findings with valid section numbers')
    return {'naturalness': int(fields[0]), 'relevance': int(fields[1]), 'issues': issues}


def read_sheet(directory, cases, binding, seen):
    key, digest = read_json(directory / 'private.json')
    if not isinstance(key, dict) or not isinstance(key.get('nonce'), str):
        raise ValueError('Invalid reading packet key')
    nonce = key.pop('nonce')
    if key != binding or nonce in seen:
        raise ValueError('Repeated reading packet or different cohort')
    seen.add(nonce)
    items = documents(cases, nonce)
    packet = directory / 'reading'
    if bounded_file(packet / 'instructions.txt', 4096) != GUIDE.encode():
        raise ValueError('Reading instructions changed')
    raw = bounded_file(packet / 'ratings.tsv', 128 + len(items) * 2048)
    lines = raw.decode('utf-8-sig').splitlines()
    if len(lines) != len(items) + 1 or lines[0] != HEADER:
        raise ValueError('Incomplete or malformed reading sheet')
    answers = {}
    for line in lines[1:]:
        name, *fields = line.split('\t')
        if name not in items:
            raise ValueError('Unknown or duplicate reading label')
        case, role = items.pop(name)
        audit.read_surface(packet, {'name': name + '.txt', 'sha256': case[role]['sha256']})
        answers[case['id'], role] = rating(fields, binding['section_count'])
    return {'packet_sha256': digest, 'sheet_sha256': sha256(raw).hexdigest()}, answers


def matched_summary(rows):
    """Include only complete triples in score comparisons. Preserve every reported issue separately."""
    complete = [row for row in rows if not row['missing']]
    result = {'cases': len(rows), 'complete_cases': len(complete)}
    for role in audit.ROLES:
        reviewed = [row for row in rows if row['ratings'][role]]
        result[role] = {'reviewed_cases': len(reviewed),
                        'flagged_cases': sum(bool(row['issues'][role]) for row in reviewed) if reviewed else None}
        for dimension in DIMENSIONS:
            values = [row['medians'][role][dimension] for row in complete]
            result[role][dimension] = median(values) if values else None
    return result


def assess(folder, directories):
    if not directories:
        raise ValueError('Provide at least one reading packet')
    cases, binding = checked_cohort(folder)
    seen = set()
    receipts, sheets = zip(*(read_sheet(path, cases, binding, seen) for path in directories), strict=True)
    rows = []
    for case in cases:
        row = {'case': case['id'], 'split': case['split'], 'missing': [], 'issues': {}, 'ratings': {}, 'medians': {}}
        for role in audit.ROLES:
            answers = [sheet[case['id'], role] for sheet in sheets]
            row['ratings'][role] = sum(answer is not None for answer in answers)
            row['missing'].extend({'sheet': i, 'role': role} for i, answer in enumerate(answers) if answer is None)
            row['issues'][role] = [{'sheet': i, 'section_issue': issue}
                                   for i, answer in enumerate(answers) if answer for issue in answer['issues']]
            if all(answers):
                row['medians'][role] = {key: median(answer[key] for answer in answers) for key in DIMENSIONS}
        rows.append(row)
    pending = sum(len(row['missing']) for row in rows)
    total = len(sheets) * len(rows) * len(audit.ROLES)
    return {**binding, 'receipts': receipts, 'pending_documents': pending, 'rated_documents': total - pending,
            'reader_independence_verified': False, 'enough_pairs': len(cases) >= audit.MIN_PAIRS,
            'splits': {s: matched_summary([row for row in rows if row['split'] == s]) for s in audit.SPLITS},
            'cases': rows}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='operation', required=True)
    create = commands.add_parser('prepare')
    create.add_argument('cohort', type=Path)
    create.add_argument('destination', type=Path)
    score = commands.add_parser('assess')
    score.add_argument('cohort', type=Path)
    score.add_argument('packets', nargs='+', type=Path)
    args = parser.parse_args()
    if args.operation == 'prepare':
        prepare(args.cohort, args.destination)
    else:
        print(json.dumps(assess(args.cohort, args.packets), indent=2))


if __name__ == '__main__':
    main()
