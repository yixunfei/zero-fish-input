import csv
from hashlib import sha256
from io import StringIO
import unittest

from authored_notice_sources import MODA_COLUMNS, collect, moda_rows, taipei_rows
from authored_source_corpus import canonical_json


BODY = '\n'.join(f'展館所保存的{label}手稿記錄多年的地方生活。' for label in '甲乙丙丁戊己庚辛')


def moda_snapshot(rows):
    text = StringIO(newline='')
    writer = csv.writer(text)
    writer.writerow(MODA_COLUMNS)
    writer.writerows(rows)
    return ('\ufeff\ufeff' + text.getvalue()).encode('utf-8')


def release(**fields):
    return {'DataSN': '9724421', 'ArticleType': '0', 'Source': 'https://www.gov.taipei/News_Content.aspx?s=123',
            'title': '展館保存紀錄', '日期時間': '2026/12/10 08:00:00', '發布單位': '文化局', '內容': BODY} | fields


class TestAuthoredNoticeSources(unittest.TestCase):
    def test_announcement_body_keeps_exact_quoted_text_and_excludes_listings(self):
        body = BODY.replace('地方生活', '「地方生活」與 A & B')
        raw = moda_snapshot([('保存計畫', '資料開放最新快訊', '20261210', body),
                             ('資料上架', '資料集上架公告', '20261210', BODY)])
        prepared, excluded = collect(raw, moda_rows)
        self.assertEqual(excluded, {'dataset-listing': 1})
        self.assertEqual(len(prepared), 1)
        row, parsed = next(iter(prepared.values()))
        self.assertEqual(row['title'], '保存計畫')
        self.assertEqual(row['authors'], ['政府資料開放平臺'])
        self.assertEqual(parsed, body.encode('utf-8'))

    def test_press_body_and_publisher_are_retained_without_contact_fields(self):
        original = release(內容=BODY.replace('地方生活', '地方生活 &amp; 歷史').replace('\n', '\r\n'),
                           聯絡人='公開資料欄位不應納入正文')
        contact = release(DataSN='9724422', 內容=BODY + '\n聯絡電話：12345678。')
        outside = release(DataSN='9724423', Source='https://example.org/News_Content.aspx?s=123')
        prepared, excluded = collect(canonical_json([original, contact, outside]), taipei_rows)
        self.assertEqual(excluded, {'embedded-contact-details': 1, 'unidentified-release': 1})
        row, parsed = prepared['taipei-9724421']
        self.assertEqual(row['authors'], ['文化局'])
        self.assertEqual(row['source_row_sha256'], sha256(canonical_json(original)).hexdigest())
        self.assertNotIn('聯絡人', row)
        self.assertEqual(parsed, BODY.replace('地方生活', '地方生活 & 歷史').encode('utf-8'))

    def test_conflicting_accepted_or_rejected_identity_cannot_enter_inventory(self):
        for first in (release(), release(內容='缺少八段。')):
            with self.subTest(has_spans=first['內容'] == BODY):
                changed = release(內容=BODY.replace('展館', '典藏室'))
                prepared, excluded = collect(canonical_json([first, changed]), taipei_rows)
                self.assertEqual(prepared, {})
                self.assertGreater(excluded['conflicting-record-id'], 0)


if __name__ == '__main__':
    unittest.main()
