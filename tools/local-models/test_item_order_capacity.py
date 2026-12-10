import unittest

from interval_reference import MAX_CHOICES
from item_order_capacity import byte_capacity, minimum_items, visible_items


class ItemOrderCapacityTest(unittest.TestCase):
    def test_receiver_recovers_complete_exact_items_from_either_order(self):
        first = '- 海桥展厅 9:00，南门开放。'
        second = '- Admission is free. Details at https://example.invalid/a.'
        self.assertEqual((first, second), visible_items(first + '\n' + second))
        self.assertEqual((second, first), visible_items(second + '\n' + first))

    def test_noncanonical_surfaces_cannot_define_the_item_space(self):
        for text in ('- A', '- A\n- A', '- A\r\n- B', '- A\n- ', '- A\n- B\n', '- A\n - B', '- A\n-  B'):
            with self.subTest(text=text), self.assertRaises(ValueError):
                visible_items(text)

    def test_exact_thresholds_do_not_round_fractional_bytes_up(self):
        self.assertEqual(0, byte_capacity(5))
        self.assertEqual(1, byte_capacity(6))
        self.assertEqual(48, minimum_items(25))
        self.assertEqual(207, minimum_items(162))
        self.assertEqual(225, minimum_items(179))
        for size in (1, 2, 25, 162, 179, byte_capacity(MAX_CHOICES)):
            count = minimum_items(size)
            self.assertLess(byte_capacity(count - 1), size)
            self.assertGreaterEqual(byte_capacity(count), size)

    def test_out_of_range_capacity_requests_fail(self):
        for count in (1, MAX_CHOICES + 1, True, 6.0):
            with self.subTest(count=count), self.assertRaises(ValueError):
                byte_capacity(count)
        for size in (0, 10**20, True, 1.0):
            with self.subTest(size=size), self.assertRaises(ValueError):
                minimum_items(size)
