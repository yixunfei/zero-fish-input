from hashlib import sha256
import json
from pathlib import Path
import unittest

from interval_reference import CarrierCapacityError, TOTAL
from sectioned_reference import envelope_context
from wording_reference import PublicWording


OPENINGS = (
    '## Library hours\nFriday sessions run 10:00–11:00 and 13:00–14:00.',
    '## 材料领取\n海桥工作室有三十六张纸和十二把剪刀。',
    '## Venue\nCheck in at the east desk. See https://example.org/check-in for the map.',
    '## 工具归还\n请把北侧服务台标有「量尺」的盒子留在原处。',
)


def evenly_ranked(_, options):
    return tuple((index, TOTAL // len(options)) for index in range(len(options)))


class PublicWordingTest(unittest.TestCase):
    def setUp(self):
        self.layout = PublicWording(tuple(tuple(f'Section {section}, line {index}.' for index in range(16))
                                          for section in range(4)))

    def authenticate(self, data, context):
        if context == envelope_context(OPENINGS):
            return data

    def test_all_one_byte_frames_keep_the_same_openings(self):
        carriers = set()
        for number in range(256):
            data = bytes([number])
            carrier = self.layout.encode(OPENINGS, data, evenly_ranked)
            carriers.add(carrier)
            self.assertEqual(OPENINGS, self.layout.parse(carrier)[0])
            self.assertEqual(data, self.layout.decode(carrier, 1, evenly_ranked, self.authenticate))
        self.assertEqual(256, len(carriers))
        self.assertEqual(16, self.layout.capacity_bits())

    def test_reject_over_capacity_before_contacting_the_model(self):
        def unexpected_ranking(*_):
            self.fail('A frame above the theoretical limit reached the model')

        with self.assertRaises(CarrierCapacityError):
            self.layout.encode(OPENINGS, bytes(162), unexpected_ranking)

    def test_ideal_weights_can_reach_the_counting_bound(self):
        for data in (b'\x00\x00', b'\x36\x19', b'\xff\xff'):
            with self.subTest(data=data):
                surface = self.layout.encode(OPENINGS, data, evenly_ranked)
                self.assertEqual(data, self.layout.decode(surface, 2, evenly_ranked, self.authenticate))

    def test_worse_weighted_capacity_is_explicit(self):
        def heavily_skewed(_, options):
            return ((0, TOTAL - len(options) + 1), *((index, 1) for index in range(1, len(options))))

        with self.assertRaises(CarrierCapacityError):
            self.layout.encode(OPENINGS, b'\x00', heavily_skewed)

    def test_factual_edits_never_authenticate(self):
        original = self.layout.encode(OPENINGS, b'\x99', evenly_ranked)
        for before, after in (('10:00', '09:00'), ('13:00–14:00', '12:00–12:00'),
                              ('海桥', '河畔'), ('check-in', 'map'), ('量尺', '尺子')):
            with self.subTest(before=before), self.assertRaisesRegex(ValueError, 'authentication'):
                self.layout.decode(original.replace(before, after), 1, evenly_ranked, self.authenticate)

    def test_extra_claim_or_changed_tail_is_rejected(self):
        openings, selected = self.layout.parse(self.layout.encode(OPENINGS, b'\x99', evenly_ranked))
        unreviewed = self.layout.render(openings, selected) + '\n归还不需要预先登记。'
        with self.assertRaisesRegex(ValueError, 'wording inventory'):
            self.layout.decode(unreviewed, 1, evenly_ranked, self.authenticate)
        edited = self.layout.render(openings, (*selected[:-1], 1))
        with self.assertRaisesRegex(ValueError, 'Noncanonical wording'):
            self.layout.decode(edited, 1, evenly_ranked, self.authenticate)

    def test_model_cannot_add_id_or_omit_a_reviewed_option(self):
        def bad_ranking(_, options):
            return (*evenly_ranked('', options)[1:], (17, TOTAL // len(options)))

        with self.assertRaisesRegex(ValueError, 'exactly the reviewed alternatives'):
            self.layout.encode(OPENINGS, b'\x55', bad_ranking)

    def test_frozen_mandarin_model_weights_and_surfaces(self):
        fixture = Path(__file__).with_name('fixtures') / 'mandarin-reviewed-wording.json'
        vector = json.loads(fixture.read_text(encoding='utf-8'))
        openings = tuple(vector['openings'])
        layout = PublicWording(vector['alternatives'])
        weights = dict(zip(openings, vector['weights'], strict=True))
        expected_carriers = {item['value']: item for item in vector['carriers']}

        def rank(opening, _):
            return tuple(enumerate(weights[opening]))

        def authenticate(value, context):
            if context == envelope_context(openings):
                return value

        recovered = bytearray()
        for number in range(256):
            data = bytes([number])
            try:
                carrier = layout.encode(openings, data, rank)
            except CarrierCapacityError:
                continue
            self.assertEqual(data, layout.decode(carrier, 1, rank, authenticate))
            recovered.append(number)
            if number in expected_carriers:
                raw = carrier.encode('utf-8')
                self.assertEqual(expected_carriers[number]['bytes'], len(raw))
                self.assertEqual(expected_carriers[number]['sha256'], sha256(raw).hexdigest())
        self.assertEqual(set(), set(expected_carriers) - set(recovered))
        self.assertEqual(vector['one_byte_count'], len(recovered))
        self.assertEqual(vector['one_byte_values_sha256'], sha256(recovered).hexdigest())


if __name__ == '__main__':
    unittest.main()
