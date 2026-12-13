from math import log2
import unittest

import interval_reference as codec
import rolling_section_reference as rolling
from rolling_capacity import Capacity
from test_rolling_section_reference import ENVELOPE, PARTS, SALT, SELECTED, SOURCES, ShortSections, public_root, send


class CapacityTest(unittest.TestCase):
    def measure(self, capacity, model):
        return rolling._encode(SOURCES, ENVELOPE, SALT, SELECTED, public_root, model,
                               PARTS, PARTS, observe=capacity.observe)

    def test_cross_section_measurement_preserves_the_visible_path_and_ignores_tail(self):
        meter = Capacity(PARTS)
        self.assertEqual(self.measure(meter, ShortSections()), send())
        result = meter.report()
        self.assertEqual(result['completed_bits'], (16 + 1 + len(ENVELOPE)) * 8)
        self.assertEqual(result['required_bits'], result['information_bits'])
        self.assertEqual(result['remaining_width_bits'], 0)
        self.assertEqual(result['boundary_overhead_bits'], 0)
        self.assertEqual(result['sections'][0], dict(tokens=33, forced=1, information_bits=64.0))
        self.assertEqual(result['sections'][6]['tokens'], 0)
        self.assertEqual(result['blocks'][0]['tokens'], 65)
        self.assertEqual(sum(s['tokens'] for s in result['sections']), sum(b['tokens'] for b in result['blocks']))

    def test_exhaustion_measures_the_unfinished_block_without_returning_partial_text(self):
        meter = Capacity(PARTS)
        with self.assertRaisesRegex(codec.CarrierCapacityError, 'exhausted'):
            self.measure(meter, ShortSections((12,) * len(PARTS)))
        result = meter.report()
        self.assertEqual(result['completed_bits'], 136)
        self.assertEqual(result['information_bits'], 7 * 11 * 2)
        self.assertEqual(result['remaining_width_bits'], result['required_bits'] - result['information_bits'])
        self.assertEqual(result['blocks'][2]['information_bits'], 18)
        self.assertFalse(result['blocks'][2]['complete'])
        self.assertEqual(result['blocks'][3]['tokens'], 0)

    def test_boundary_waste_does_not_carry_into_the_next_block(self):
        meter = Capacity((1, 1))
        meter.observe(0, 0, 2, 1, False)
        for _ in range(7):
            meter.observe(0, 0, 2, 1, False)
        self.assertFalse(meter.report()['blocks'][0]['complete'])
        meter.observe(0, 0, 2, 20000, True)
        result = meter.report()
        self.assertAlmostEqual(result['boundary_overhead_bits'], log2(codec.TOTAL / 20000))
        self.assertEqual(result['remaining_width_bits'], 24)
        self.assertEqual(result['completed_bits'], 128)
        with self.assertRaises(ValueError):
            meter.observe(0, 0, 2, 1, True)

    def test_only_valid_wire_partitions_can_be_measured(self):
        for parts in ((), (1,), (0, 1), (True, 2), (1, -1), (128, 128), (1,) * 9):
            with self.assertRaises(ValueError):
                Capacity(parts)
