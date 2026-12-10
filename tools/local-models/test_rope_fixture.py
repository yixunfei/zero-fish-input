from decimal import Decimal
import hashlib
import itertools
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

import rope_fixture


BASE_DIGEST = "55bf6aa7bfd29a676e72e8d60746d70f0db130ca04840cf44d92bf8bd05b613f"
EXTENDED_DIGEST = "6a4d2a47618dd6589005686269a4f745082373bf60d12ede87a1da1b55f13024"
LONG_DIGEST = "dae708936b18c4c93418d6b746717a7fd926d28b7eaca726b1ac317bbd99e525"


class TestRopeFixture(unittest.TestCase):
    def test_binary32_halfway_uses_even_significand(self):
        first_midpoint = Decimal.from_float(1.0 + 2**-24)
        second_midpoint = Decimal.from_float(1.0 + 3 * 2**-24)
        self.assertEqual(rope_fixture.round_to_word(first_midpoint), 0x3F800000)
        self.assertEqual(rope_fixture.round_to_word(second_midpoint), 0x3F800002)
        self.assertEqual(rope_fixture.round_to_word(second_midpoint.copy_negate()), 0xBF800002)

    def test_first_cross_platform_disagreement_uses_the_reference_rounding(self):
        rows = list(itertools.islice(rope_fixture.iter_rows(), 7))
        self.assertEqual(rows[0], (0x3F800000, 0) * 64)
        # This pair produced two adjacent single-precision sine values on the
        # reviewed Windows and Android libm builds.
        self.assertEqual(rows[6][28:30], (0x3F752676, 0x3E937A16))

    def test_tables_have_frozen_little_endian_digests(self):
        with TemporaryDirectory() as directory:
            output = Path(directory) / "fixed-rope.inc"
            for positions, expected in ((256, BASE_DIGEST), (512, EXTENDED_DIGEST), (2048, LONG_DIGEST)):
                with self.subTest(positions=positions):
                    digest = rope_fixture.write_include(output, positions)
                    self.assertEqual(digest, expected)
                    lines = output.read_text(encoding="ascii").splitlines()
                    self.assertEqual(lines[1], f"static const uint32_t zi_fixture_rope[{positions}][128] = {{")
                    rows = [line.strip().removeprefix("{").removesuffix("},").split(", ") for line in lines[2:-1]]
                    self.assertEqual(len(rows), positions)
                    self.assertTrue(all(len(values) == rope_fixture.DIMENSIONS for values in rows))
                    payload = b"".join(
                        struct.pack("<I", int(word.removesuffix("u"), 16)) for row in rows for word in row
                    )
                    self.assertEqual(hashlib.sha256(payload).hexdigest(), digest)
                    self.assertEqual(hashlib.sha256(payload[:256 * 128 * 4]).hexdigest(), BASE_DIGEST)
                    if positions >= 512:
                        self.assertEqual(hashlib.sha256(payload[:512 * 128 * 4]).hexdigest(), EXTENDED_DIGEST)

    def test_invalid_position_count_preserves_existing_output(self):
        with TemporaryDirectory() as directory:
            output = Path(directory) / "fixed-rope.inc"
            output.write_bytes(b"existing fixture")
            with self.assertRaisesRegex(ValueError, "position count"):
                rope_fixture.write_include(output, 257)
            self.assertEqual(output.read_bytes(), b"existing fixture")
