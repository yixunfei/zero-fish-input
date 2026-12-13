from hashlib import sha256
import unittest

import interval_reference as codec
import rolling_section_reference as rolling
import sectioned_reference as sections
from test_sectioned_reference import Model, OPENINGS, PAYLOAD, PROFILE, SALT, frame, public_root, verify
from test_utf8_group_reference import Model as GroupedModel


PARTS = (7, 26, 25, 26, 26, 26, 0, 26)
SOURCES = OPENINGS + tuple(f'## Chapter {n}\nOriginal paragraph {n}.' for n in range(5, 9))
LIMITS = (33, 36, 126, 90, 53, 250, 0, 230)
SELECTED = rolling.profile_for(PROFILE, PARTS)
ENVELOPE = frame(SOURCES, SELECTED, part_bytes=PARTS)


class ShortSections(Model):
    """The first section ends during salt, the second during length, the fifth after just 13 bytes."""

    def __init__(self, limits=LIMITS):
        self.limits = limits
        self.visited = set()

    def remaining(self, prefix):
        front, body = self.render(prefix).split('\n\n')
        index = SOURCES.index(front)
        self.visited.add(index)
        return self.limits[index] - len(body)

    def predict(self, prefix):
        remaining = self.remaining(prefix)
        if not remaining:
            return None
        if remaining == 1:
            return ((ord('.'), codec.TOTAL),)
        return super().predict(prefix)

    def natural_end(self, prefix):
        return self.remaining(prefix) == 0


def send(model=None):
    return rolling.encode(SOURCES, ENVELOPE, SALT, PROFILE, public_root, model or ShortSections(), parts=PARTS)


def receive(text, model=None, authenticate=verify):
    return rolling.decode(text, PROFILE, public_root, model or ShortSections(), authenticate, parts=PARTS)


class ReplayReader(Model):
    def predict(self, _prefix):
        raise AssertionError('Unexpected fallback to live inference')

    def natural_end(self, _prefix):
        raise AssertionError('End decisions must come from the replayed prefix')


def replay_rows(model, prefix, body):
    for offset in range(len(body) + 1):
        current = prefix + body[:offset]
        row = model.predict(current)
        yield row, row is None and model.natural_end(current)


class TestRollingSections(unittest.TestCase):
    def test_sender_reviews_only_complete_visible_replies_including_the_last_tail(self):
        checked = []

        def review(index, opening, reply):
            self.assertEqual(opening, SOURCES[index])
            checked.append((index, reply))

        text = rolling._encode(SOURCES, ENVELOPE, SALT, SELECTED, public_root, ShortSections(),
                               PARTS, PARTS, review_section=review)
        self.assertEqual(text, send())
        blocks = text.split(sections.SECTION_BREAK)
        self.assertEqual(checked, [(i, blocks[i].partition('\n\n')[2]) for i, size in enumerate(PARTS) if size])
        self.assertEqual(receive(text), PAYLOAD)
        for kwargs in ({'observed': ()}, {'replay': self.fail}):
            with self.assertRaisesRegex(ValueError, 'sender'):
                rolling.SectionPath(SOURCES, PARTS, ShortSections(), review_section=review, **kwargs)

    def test_replay_stops_at_first_incompatible_token_without_reading_ahead(self):
        def replay(_prefix, _body):
            yield ((ord('z'), codec.TOTAL),), False
            self.fail('Rejected section was read past its first incompatible token')

        with self.assertRaisesRegex(ValueError, 'outside the frozen profile'):
            rolling.decode(send(), PROFILE, lambda _: self.fail('Unexpected salt'), ReplayReader(),
                           lambda *_: self.fail('Unexpected authentication'), parts=PARTS, replay=replay)

    def test_replay_rejects_moved_prefix_and_surplus_after_the_final_prediction(self):
        prefix, body = (1, 2), (3,)
        row = ((3, codec.TOTAL),), False
        rows = rolling.VisibleRows(lambda *_: (row, (None, True), None), prefix, body)
        self.assertEqual(rows.take(prefix), row)
        with self.assertRaisesRegex(ValueError, 'token path'):
            rows.take(prefix + (4,))
        with self.assertRaisesRegex(ValueError, 'number of replayed'):
            rows.finish()

    def test_replay_binds_natural_ends_to_visible_sections_and_preserves_the_tail(self):
        reader = ShortSections()
        calls = []

        def replay(prefix, body):
            calls.append(reader.render(prefix).removesuffix(codec.PARAGRAPH_BREAK))
            return replay_rows(reader, prefix, body)

        text = send()
        self.assertEqual(rolling.decode(text, PROFILE, public_root, ReplayReader(), verify,
                                        parts=PARTS, replay=replay), PAYLOAD)
        self.assertEqual(calls, [opening for opening, size in zip(SOURCES, PARTS, strict=True) if size])
        with self.assertRaises(ValueError):
            rolling.decode(text + '.', PROFILE, public_root, ReplayReader(),
                           lambda *_: self.fail('Unexpected authentication'), parts=PARTS, replay=replay)

    def test_replay_rejects_filtered_stops_conflicting_flags_and_wrong_row_counts(self):
        text = send()
        for fault in ('filtered', 'conflict', 'untyped', 'missing', 'extra'):
            calls = []

            def replay(prefix, body):
                calls.append(prefix)
                rows = list(replay_rows(ShortSections(), prefix, body))
                self.assertEqual(rows[-1], (None, True))
                if fault == 'filtered':
                    rows[-1] = None, False
                elif fault == 'conflict':
                    rows[0] = rows[0][0], True
                elif fault == 'untyped':
                    rows[-1] = None, 1
                elif fault == 'missing':
                    rows.pop()
                else:
                    rows.append((None, True))
                return rows

            with self.subTest(fault=fault), self.assertRaises(ValueError):
                rolling.decode(text, PROFILE, lambda _: self.fail('Unexpected salt'), ReplayReader(),
                               lambda *_: self.fail('Unexpected authentication'), parts=PARTS, replay=replay)
            self.assertEqual(len(calls), 1)

    def test_short_sections_preserve_the_same_arithmetic_interval_and_full_envelope(self):
        with self.assertRaises(codec.CarrierCapacityError):
            sections.encode(SOURCES, ENVELOPE, SALT, SELECTED, public_root, ShortSections(),
                            part_bytes=PARTS, strict_tail=True)
        sender = ShortSections()
        text = send(sender)
        receiver = ShortSections()
        self.assertEqual(receive(text, receiver), PAYLOAD)
        self.assertEqual(sender.visited, {0, 1, 2, 3, 4, 5, 7})
        self.assertEqual(receiver.visited, sender.visited)
        self.assertIn(SOURCES[6] + '\n\n' + SOURCES[7], text)
        self.assertEqual(sha256(text.encode()).hexdigest(),
                         'aa89a4aea2cd1f2229fa89ab85439d18d455d85fefe0c1a4c160bc53ada83d5c')

    def test_long_sections_close_at_the_first_sentence_after_their_cumulative_target(self):
        text = send(Model())
        self.assertEqual(receive(text, Model()), PAYLOAD)
        consumed = 0
        target = 4 * (codec.SALT_BYTES + 1)
        for source, block, length in zip(SOURCES, text.split(sections.SECTION_BREAK), PARTS, strict=True):
            body = block.partition('\n\n')[2]
            if not length:
                self.assertFalse(body)
                continue
            target += 4 * length
            self.assertIn(source + '\n\n' + body, text)
            self.assertTrue(body.endswith('.'))
            self.assertGreaterEqual(len(body), target - consumed)
            self.assertNotIn('.', body[target - consumed - 1:-1])
            consumed += len(body)
        self.assertNotEqual(rolling.profile_for(PROFILE, PARTS), PROFILE)
        self.assertNotEqual(rolling.profile_for(PROFILE, PARTS), rolling.profile_for(PROFILE, PARTS[::-1]))

    def test_split_character_continuations_remain_canonical_across_visible_cuts(self):
        text = send(GroupedModel())
        self.assertIn('鑄', text)
        self.assertEqual(receive(text, GroupedModel()), PAYLOAD)
        with self.assertRaises(ValueError):
            receive(text.replace('鑄', '鑅', 1), GroupedModel())

    def test_soft_limit_moves_an_unfinished_block_only_at_a_sentence_boundary(self):
        class SlowStart(Model):
            def predict(self, prefix):
                source, body = self.render(prefix).split('\n\n')
                if source != SOURCES[0]:
                    return super().predict(prefix)
                if len(body) > rolling.SOFT_LIMIT:
                    raise AssertionError('Prediction continued beyond the first complete sentence at the limit')
                token = '.' if len(body) in (1, rolling.SOFT_LIMIT) else 'a'
                return ((ord(token), codec.TOTAL),)

        text = send(SlowStart())
        first = text.split(sections.SECTION_BREAK)[0].partition('\n\n')[2]
        self.assertEqual(len(first), rolling.SOFT_LIMIT + 1)
        self.assertEqual(receive(text, SlowStart()), PAYLOAD)

    def test_long_unpunctuated_runs_cannot_leave_later_active_sections_empty(self):
        class SparsePunctuation(Model):
            def predict(self, prefix):
                body = self.render(prefix).partition('\n\n')[2]
                if len(body) % 100 == 99:
                    return ((ord('.'), codec.TOTAL),)
                return tuple((ord(token), codec.TOTAL // 16) for token in 'abcdefghijklmnop')

        with self.assertRaisesRegex(codec.CarrierCapacityError, 'Missing visible continuation'):
            send(SparsePunctuation())

    def test_filtered_or_incomplete_endings_cannot_move_to_the_next_opening(self):
        class Filtered(ShortSections):
            def natural_end(self, prefix):
                return False

        class Truncated(ShortSections):
            def predict(self, prefix):
                if self.remaining(prefix) == 1:
                    return ((ord('a'), codec.TOTAL),)
                return super().predict(prefix)

        for model in (Filtered(), Truncated()):
            with self.assertRaisesRegex(codec.CarrierCapacityError, 'complete natural'):
                send(model)
            self.assertEqual(model.visited, {0})

    def test_insufficient_total_capacity_and_missing_sentence_stop_the_whole_frame(self):
        class NoSentence(Model):
            def predict(self, prefix):
                return ((ord('x'), codec.TOTAL),)

        with self.assertRaisesRegex(codec.CarrierCapacityError, 'exhausted'):
            send(ShortSections((9,) * 8))
        with self.assertRaisesRegex(codec.CarrierCapacityError, 'sentence boundary'):
            send(NoSentence())

    def test_moved_cut_extra_tail_and_opening_only_text_fail_before_authentication(self):
        text = send()
        first, second, *rest = text.split(sections.SECTION_BREAK)
        front, body = second.split('\n\n')
        cut = first.rindex('.', 0, len(first) - 1) + 1
        moved = sections.SECTION_BREAK.join([first[:cut], front + '\n\n' + first[cut:] + body, *rest])
        for changed in (moved, text + '.', text.replace(SOURCES[6], SOURCES[6] + '\n\n.'), text.rstrip('.'),
                        text.replace(SOURCES[0] + '\n\n', SOURCES[0] + '\n\n' + 'a' * rolling.SECTION_LIMIT)):
            with self.assertRaises(ValueError):
                receive(changed, authenticate=lambda *_: self.fail('Unexpected authentication'))

    def test_omitted_active_body_is_rejected_before_any_prediction(self):
        first, *rest = send().split(sections.SECTION_BREAK)
        missing = sections.SECTION_BREAK.join([first.partition('\n\n')[0], *rest])
        reader = ShortSections()
        with self.assertRaisesRegex(ValueError, 'section length'):
            receive(missing, reader)
        self.assertFalse(reader.visited)

    def test_changed_facts_wrong_passphrase_profile_and_corrupted_tag_return_no_data(self):
        text = send(Model())
        for changed, base, derive in ((text.replace('12 visitors', '13 visitors'), PROFILE, public_root),
                                      (text, bytes(32), public_root), (text, PROFILE, lambda _: bytes(32))):
            with self.assertRaises(ValueError):
                rolling.decode(changed, base, derive, Model(), verify, parts=PARTS)
        damaged = ENVELOPE[:-1] + bytes([ENVELOPE[-1] ^ 1])
        changed = rolling.encode(SOURCES, damaged, SALT, PROFILE, public_root, Model(), parts=PARTS)
        with self.assertRaisesRegex(ValueError, 'authentication failed'):
            receive(changed, Model())

    def test_complete_source_echo_stops_generation(self):
        copied = (SOURCES[0].partition('\n')[0] + '\na', *SOURCES[1:])
        with self.assertRaisesRegex(codec.CarrierCapacityError, 'copied'):
            rolling.encode(copied, ENVELOPE, SALT, PROFILE, public_root, Model(), parts=PARTS)
