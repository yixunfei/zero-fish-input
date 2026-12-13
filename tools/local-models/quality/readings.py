"""Blind bilingual ratings for the fixed, public host exercise only."""
import argparse
import base64
import hashlib
import json
from pathlib import Path
import re
import secrets
from statistics import median
import zipfile

MODELS = ('qwen3-0-6b', 'qwen3-1-7b', 'phi-4-mini-instruct', 'qwen3-4b')
CASES = '4d2a731615c31b93dd651e5e33e5cf39881f199ec385b68fc647ce31959dcfde'
LABELS = {'ASK': '提问', 'POLISH': '润色', 'REWRITE': '改写'}
HEADER = '编号\t准确度\t流畅度\t问题'
ISSUES = ('时间', '数量', '名字', '编号', '链接', '否定', '意图', '添加', '遗漏', '答错', '照抄', '语言', '表达', '其他')
GUIDE = """请独立阅读每一组请求和回答，在 ratings.tsv 中按编号评分。回答来自同一组公开练习。
提问看答案和指定格式。润色看表达是否更顺畅。改写还要看是否重新组织了原文。
请核对改期方向、否定、称呼、数量、网址和编号。留意有没有改变原文语言，或把待编辑的问题当作向你提问。
准确度和流畅度各填 1 到 5 分。准确度 1 表示答错或改变关键事实，3 表示有遗漏，5 表示完全满足要求。
流畅度 1 表示难以理解，3 表示基本通顺，5 表示自然得体。2 和 4 表示介于两档之间。
有问题时在最后一列填写下列词语，多个用英文逗号隔开。没有问题填「无」。暂未评分的行保留原样。
""" + '、'.join(ISSUES) + '\n'


def digest(data):
    return hashlib.sha256(data).hexdigest()


def decode(text):
    value = base64.b64decode(text, validate=True).decode('utf-8')
    if not value.strip() or len(value) > 32768 or any(c < ' ' and c not in '\n\t' for c in value):
        raise ValueError('Invalid public sample')
    return value


def load(data):
    rows = data.decode('ascii').splitlines()
    if len(rows) != 64:
        raise ValueError('Expected all four models and 16 cases each')
    records = []
    for i, model in enumerate(MODELS):
        block = [line.split('\t') for line in rows[i * 16:(i + 1) * 16]]
        if digest(''.join('\t'.join(row[2:6]) + '\n' for row in block).encode()) != CASES:
            raise ValueError('Public drafts or their order changed')
        if len({row[1] for row in block}) != 1:
            raise ValueError('Mixed releases')
        for name, release, key, action, draft, literals, prompt, ns, answer in block:
            if name != model or not all(re.fullmatch('[a-f0-9]{64}', h) for h in (release, prompt)):
                raise ValueError('Unexpected model or digest')
            if not ns.isdigit() or int(ns) <= 0:
                raise ValueError('Invalid duration')
            records.append(dict(model=model, release=release, key=key, action=action, draft=decode(draft),
                                literals=decode(literals).split('|'), answer=decode(answer), ms=int(ns) / 1e6))
    if len({r['release'] for r in records}) != len(MODELS):
        raise ValueError('Repeated release')
    return records


def group(records):
    # A verbatim answer to the same request gets exactly one independent reading.
    groups = {}
    for i, row in enumerate(records):
        groups.setdefault((row['key'], row['answer']), []).append(i)
    return list(groups.values())


def prepare(data, folder):
    records = load(data)
    groups = group(records)
    secrets.SystemRandom().shuffle(groups)
    key = {secrets.token_hex(8): indices for indices in groups}
    if len(key) != len(groups):
        raise ValueError('Duplicate item')
    pages = []
    for code, indices in key.items():
        row = records[indices[0]]
        pages.append(f"【{code}】 {LABELS[row['action']]}\n{row['draft']}\n\n回答\n{row['answer']}\n")
    form = HEADER + '\n' + ''.join(code + '\t-\t-\t-\n' for code in key)
    folder.mkdir()
    with zipfile.ZipFile(folder / 'readers.zip', 'x', compression=zipfile.ZIP_DEFLATED) as z:
        for name, text in [('说明.txt', GUIDE), ('公开练习.txt', '\n\n'.join(pages)), ('ratings.tsv', form)]:
            z.writestr(name, text.encode('utf-8-sig'))
    (folder / 'private.json').write_text(json.dumps({'run': digest(data), 'order': key}), encoding='ascii')


def read_scores(order, text):
    lines = text.splitlines()
    if not lines or lines[0] != HEADER:
        raise ValueError('Unknown score sheet')
    seen, result = set(), {}
    for line in lines[1:]:
        code, fidelity, fluency, flags = line.split('\t')
        if code in seen or code not in order:
            raise ValueError('Unknown or repeated item')
        seen.add(code)
        if (fidelity, fluency, flags) == ('-', '-', '-'):
            continue
        if any(score not in ('1', '2', '3', '4', '5') for score in (fidelity, fluency)):
            raise ValueError('Use whole scores between 1 and 5')
        issues = [] if flags == '无' else flags.split(',')
        if not set(issues).issubset(ISSUES) or len(set(issues)) != len(issues):
            raise ValueError('Invalid issue list')
        for i in order[code]:
            result[i] = (int(fidelity), int(fluency), issues)
    if seen != set(order):
        raise ValueError('Missing items')
    return result


def assess(data, mapping, sheet=None):
    records = load(data)
    order = mapping['order']
    if (mapping['run'] != digest(data) or sorted(order.values()) != sorted(group(records))
            or any(not re.fullmatch('[0-9a-f]{16}', code) for code in order)):
        raise ValueError('Mismatched run or key')
    scores = {} if sheet is None else read_scores(order, sheet)
    complete = {r['key'] for r in records}
    for i, row in enumerate(records):
        if i not in scores:
            complete.discard(row['key'])
    report = {'run': digest(data), 'unique_items': len(order), 'complete_questions': len(complete)}
    for model in MODELS:
        block = [(i, r) for i, r in enumerate(records) if r['model'] == model]
        results = [scores[i] for i, r in block if r['key'] in complete]
        report[model] = {
            'release': block[0][1]['release'],
            'median_host_ms': round(median(r['ms'] for i, r in block), 1),
            'literal_review': [r['key'] for i, r in block if any(
                token.casefold() not in r['answer'].casefold() for token in r['literals'])],
            'unchanged_edits': [r['key'] for i, r in block if r['action'] != 'ASK' and r['draft'] == r['answer']],
            'reported_issues': {r['key']: scores[i][2] for i, r in block if i in scores and scores[i][2]},
            'median_fidelity': median(s[0] for s in results) if results else None,
            'median_fluency': median(s[1] for s in results) if results else None,
        }
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('run', type=Path)
    parser.add_argument('folder', type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--prepare', action='store_true')
    mode.add_argument('--sheet', type=Path)
    args = parser.parse_args()
    raw = args.run.read_bytes()
    if args.prepare:
        prepare(raw, args.folder)
    key = json.loads((args.folder / 'private.json').read_bytes())
    sheet = args.sheet.read_text(encoding='utf-8-sig') if args.sheet else None
    print(json.dumps(assess(raw, key, sheet), ensure_ascii=False, indent=2))
