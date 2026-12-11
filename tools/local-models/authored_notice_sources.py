"""Stage exact visible text from two public Traditional Chinese notice snapshots."""

import argparse
from collections import Counter
import csv
from hashlib import sha256
from html import unescape
from io import StringIO
import json
from pathlib import Path
import re
from urllib.parse import urlsplit

from authored_source_corpus import SOURCE_LIMIT, bounded_file, canonical_json, normalized_key, source_spans


ARCHIVE_LIMIT = 16 * 1024 * 1024
ROW_LIMIT = 50_000
LICENSE = 'https://data.gov.tw/license'
SOURCES = {
    'moda-notices': {'name': '數位發展部', 'license': LICENSE, 'catalog': 'https://data.gov.tw/dataset/15947',
                     'notice': '資料提供：數位發展部，政府資料開放平臺「最新消息」刊登清單。'},
    'taipei-press': {'name': '臺北市政府資訊局', 'license': LICENSE, 'catalog': 'https://data.gov.tw/dataset/128337',
                     'notice': '資料提供：臺北市政府資訊局，臺北市市政網站整合平台之新聞稿。逐則署名依發布單位。'},
}
CONTACT = re.compile(r'(?:聯絡人|聯絡電話|聯絡方式|承辦人員)\s*[：:]|[\w.+-]+@[\w.-]+\.[A-Za-z]{2,}')
MODA_COLUMNS = ('標題', '類別', '發布日期', '內容')
MODA_LISTINGS = frozenset(('資料集上架公告', '資料集下架公告'))


def moda_rows(raw, excluded):
    reader = csv.DictReader(StringIO(raw.decode('utf-8').lstrip('\ufeff'), newline=''))
    if tuple(reader.fieldnames or ()) != MODA_COLUMNS:
        raise ValueError('Unexpected open data announcement columns')
    for index, row in enumerate(reader, 1):
        if index > ROW_LIMIT or set(row) != set(MODA_COLUMNS) or None in row.values():
            raise ValueError('Invalid or overlarge open data announcement snapshot')
        title, category, date, body = (row[column].strip() for column in MODA_COLUMNS)
        if category in MODA_LISTINGS:
            excluded['dataset-listing'] += 1
            continue
        if not normalized_key(title) or not re.fullmatch('[0-9]{8}', date):
            excluded['unidentified-notice'] += 1
            continue
        work_id = 'moda-' + sha256(f'{date}\0{title}'.encode()).hexdigest()[:24]
        yield {
            'id': work_id, 'authors': ['政府資料開放平臺'], 'publication': date, 'category': category,
            'source': 'moda-notices', 'source_field': '內容', 'source_url': SOURCES['moda-notices']['catalog'],
            'title': title, 'work_group': f'moda-{normalized_key(title)}',
            'source_row_sha256': sha256(canonical_json(row)).hexdigest(),
        }, body


def taipei_rows(raw, excluded):
    rows = json.loads(raw.decode('utf-8-sig'))
    if not isinstance(rows, list) or len(rows) > ROW_LIMIT:
        raise ValueError('Invalid or overlarge city press snapshot')
    fields = ('DataSN', 'ArticleType', 'Source', 'title', '日期時間', '發布單位', '內容')
    for row in rows:
        if not isinstance(row, dict) or any(not isinstance(row.get(key), str) for key in fields):
            raise ValueError('Unexpected city press record')
        serial, kind, url, title, date, publisher, body = (row[key].strip() for key in fields)
        uri = urlsplit(url)
        if kind != '0' or not serial.isascii() or not serial.isdecimal() or len(serial) > 12 or not date:
            excluded['unidentified-release'] += 1
            continue
        if (uri.scheme != 'https' or uri.netloc != 'www.gov.taipei' or uri.path != '/News_Content.aspx'
                or not uri.query or not normalized_key(title) or not normalized_key(publisher)):
            excluded['unidentified-release'] += 1
            continue
        yield {
            'id': f'taipei-{serial}', 'authors': [publisher], 'publication': date,
            'source': 'taipei-press', 'source_field': '內容', 'source_url': url, 'title': title,
            'work_group': f'taipei-{normalized_key(title)}',
            'source_row_sha256': sha256(canonical_json(row)).hexdigest(),
        }, unescape(body)


def collect(raw, parse):
    result, identities, ambiguous = {}, {}, set()
    excluded = Counter()
    for row, body in parse(raw, excluded):
        identifier = row['id']
        digest = row['source_row_sha256']
        if identifier in ambiguous:
            excluded['conflicting-record-id'] += 1
            continue
        if identifier in identities:
            if identities[identifier] == digest:
                excluded['duplicate-record'] += 1
            else:
                removed = result.pop(identifier, None)
                ambiguous.add(identifier)
                excluded['conflicting-record-id'] += 1 + int(removed is not None)
            continue
        identities[identifier] = digest
        body = body.replace('\r\n', '\n').replace('\r', '\n').strip().encode('utf-8')
        if len(body) > SOURCE_LIMIT or b'\0' in body:
            excluded['invalid-source-text'] += 1
        elif CONTACT.search(body.decode('utf-8')):
            excluded['embedded-contact-details'] += 1
        elif not source_spans(body):
            excluded['fewer-than-eight-usable-spans'] += 1
        else:
            result[identifier] = row, body
    return result, excluded


def stage(moda, taipei, destination):
    archive_paths = {'moda-notices': (moda, moda_rows), 'taipei-press': (taipei, taipei_rows)}
    records, sources = [], {}
    destination.mkdir(exist_ok=False)
    for source, (path, parse) in archive_paths.items():
        raw = bounded_file(path, ARCHIVE_LIMIT)
        prepared, excluded = collect(raw, parse)
        for identifier, (record, body) in sorted(prepared.items()):
            (destination / f'{identifier}.txt').write_bytes(body)
            records.append(record)
        sources[source] = SOURCES[source] | {'snapshot_sha256': sha256(raw).hexdigest(), 'snapshot_bytes': len(raw),
                                             'eligible_before_corpus_deduplication': len(prepared), 'excluded': dict(excluded)}
    (destination / 'index.json').write_bytes(canonical_json({'sources': sources, 'records': records}))
    return sources


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('moda_csv', 'taipei_json', 'destination'):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    print(json.dumps(stage(args.moda_csv, args.taipei_json, args.destination)))


if __name__ == '__main__':
    main()
