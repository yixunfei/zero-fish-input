import hashlib
import struct
import unittest

import interval_reference
import model_interval_rows


class TestProbabilityRows(unittest.TestCase):
    def test_exponential_mass_lookup_has_a_frozen_digest(self):
        table = model_interval_rows.exponential_masses()
        self.assertEqual(len(table), 261)
        self.assertEqual((table[0], table[-1]), (1, 1 << 24))
        encoded = struct.pack("<261I", *table)
        self.assertEqual(hashlib.sha256(encoded).hexdigest(),
                         "71fd95d26b142f0fbcf168355a3fa78faf9379c2b4b22882d13bd386dcef48f7")

    def test_relative_bins_produce_a_frozen_row_with_a_positive_tail(self):
        model_bins = [(14, -64), (12, -32), (9, 0), (33, -1024)]
        row = model_interval_rows.probability_row(model_bins)
        self.assertEqual(row, ((9, 56805), (12, 7689), (14, 1041), (33, 1)))
        self.assertEqual(row, model_interval_rows.probability_row(reversed(model_bins)))
        self.assertEqual(list(row), interval_reference.choices(lambda _: row, (), None, 0, 0))

    def test_remainders_break_ties_in_token_order(self):
        row = model_interval_rows.probability_row([(14, 0), (12, 0), (9, 0)])
        self.assertEqual(row, ((9, 21846), (12, 21845), (14, 21845)))

    def test_invalid_candidate_rows_are_rejected(self):
        invalid = (
            [], [(9, 0)], [(9, 0), (9, -1)], [(9, -2), (10, -3)],
            [(9, 0), (10, 1)], [(9, 0), (10, -1.0)], [(9, 0), (2**32, -1)],
            [(token, 0) for token in range(257)],
        )
        for candidates in invalid:
            with self.subTest(candidates=candidates[:3]):
                with self.assertRaises(ValueError):
                    model_interval_rows.probability_row(candidates)

    def test_reviewed_clauses_share_model_first_token_mass(self):
        heads = ((11, 1), (9, 2), (3, 1))
        bins = {1: -19, 2: -31}
        row = model_interval_rows.first_token_weights(heads, bins)
        self.assertEqual(row, ((3, 22050), (9, 21436), (11, 22050)))
        self.assertEqual(row, model_interval_rows.first_token_weights(reversed(heads), {2: 7, 1: 19}))
        self.assertEqual(sum(weight for _, weight in row), interval_reference.TOTAL)

    def test_same_head_gives_uniform_weights_and_missing_scores_fail(self):
        heads = ((9, 4), (3, 4))
        self.assertEqual(model_interval_rows.first_token_weights(heads, {4: 0}), ((3, 32768), (9, 32768)))
        with self.assertRaises(ValueError):
            model_interval_rows.first_token_weights(heads, {})
