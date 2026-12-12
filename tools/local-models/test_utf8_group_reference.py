from collections import Counter
import unittest

import interval_reference as codec
import sectioned_reference as sections
from check_full_envelope import SALT, public_root
from test_sectioned_reference import OPENINGS, PAYLOAD, frame, verify
from topic_continuation_reference import WIDER_RAW_CHOICES, continuation_violation
from traditional_topic_reference import TRADITIONAL_SOURCE_GROUPED_UTF8_RULES_SHA256
from utf8_group_reference import CompleteCharacterRows


LEAD = 256
END_OF_CHARACTER = 0x84
OTHER_END = 0x85
TRAILING_TEXT = 257


def native_row(*tokens, end=False):
    fillers = range(1000, 1000 + WIDER_RAW_CHOICES - len(tokens))
    return ('end=1' if end else 'end=0', *(f'{token}=0' for token in tokens),
            *(f'{token}=-1000' for token in fillers))


class Model:
    @staticmethod
    def tokenize_raw(raw):
        tokens = []
        offset = 0
        while offset < len(raw):
            if raw[offset:offset + 2] == b'\xe9\x91':
                tokens.append(LEAD)
                offset += 2
            else:
                tokens.append(raw[offset])
                offset += 1
        return tuple(tokens)

    @classmethod
    def tokenize(cls, text):
        return cls.tokenize_raw(text.encode('utf-8'))

    @staticmethod
    def render_raw(tokens):
        pieces = {LEAD: b'\xe9\x91', TRAILING_TEXT: b'\x84a'}
        return b''.join(bytes((token,)) if token < 256 else pieces.get(token, b'') for token in tokens)

    @classmethod
    def render(cls, tokens):
        return cls.render_raw(tokens).decode('utf-8', errors='strict')

    @staticmethod
    def ranked(prefix):
        if prefix[-1] == LEAD:
            return native_row(TRAILING_TEXT, END_OF_CHARACTER)
        return native_row(LEAD, ord('a'), ord('.'))

    def predictor(self, opening_prefix, *, guard=continuation_violation, ranked=None):
        return CompleteCharacterRows(opening_prefix, ranked or self.ranked, self.tokenize_raw, self.render_raw, guard)

    def predict(self, prefix):
        opening, separator, _ = self.render_raw(prefix).partition(b'\n\n')
        return self.predictor(opening + separator).predict(prefix)


class TestUtf8Groups(unittest.TestCase):
    def setUp(self):
        self.model = Model()
        self.front = '## 公開原文\n預鑄外牆。\n\n'.encode('utf-8')
        self.prefix = self.model.tokenize_raw(self.front)

    def test_fresh_reader_reconstructs_the_forced_byte_from_the_visible_prefix(self):
        sender = self.model.predictor(self.front)
        self.assertIn(LEAD, dict(sender.predict(self.prefix)))
        receiver = self.model.predictor(self.front)
        self.assertEqual(receiver.predict(self.prefix + (LEAD,)), ((END_OF_CHARACTER, codec.TOTAL),))
        self.assertEqual(self.model.render((LEAD, END_OF_CHARACTER)), '鑄')

    def test_counts_ignore_lookahead_and_reconstruction_of_the_preceding_row(self):
        model = self.model.predictor(self.front)
        counts = Counter()
        self.assertEqual(model.predict(self.prefix, counts=counts), model.predict(self.prefix))
        self.assertEqual(counts, {'admitted-split': 1, 'admitted': 2, 'empty': 61})
        for token, reason in ((LEAD, 'forced-piece'), (0xe7, 'invalid-piece')):
            prefix = self.prefix + (token,)
            self.assertEqual(model.predict(prefix, counts=counts), model.predict(prefix))
            self.assertEqual(counts[reason], 1)
        self.assertEqual(sum(counts.values()), 66)

    def test_widened_rejection_counts_each_rank_once_and_excludes_guard_text(self):
        raw = native_row(LEAD, 0xff, ord('a'), ord('1'), 0, TRAILING_TEXT)
        ranked = lambda prefix: native_row(end=True) if prefix[-1] == LEAD else raw
        guard = lambda text: continuation_violation(text) or text
        model = self.model.predictor(self.front, ranked=ranked, guard=guard)
        counts = Counter()
        self.assertIsNone(model.predict(self.prefix, counts=counts))
        self.assertEqual(counts, {'incomplete-utf8': 1, 'invalid-utf8': 2, 'guard': 1, 'numeric-character': 1,
                                  'visibility': 1, 'empty': WIDER_RAW_CHOICES - 6})

    def test_wider_forced_choice_and_natural_end_have_distinct_receipts(self):
        raw = native_row(*range(400, 464), ord('.'))
        model = self.model.predictor(self.front, ranked=lambda _: raw)
        counts = Counter()
        self.assertEqual(model.predict(self.prefix, counts=counts), ((ord('.'), codec.TOTAL),))
        self.assertEqual(counts, {'admitted': 1, 'empty': WIDER_RAW_CHOICES - 1})
        final = self.model.predictor(self.front, ranked=lambda _: native_row(end=True))
        self.assertIsNone(final.predict(self.prefix, counts=counts))
        self.assertEqual(counts['natural-end'], 1)
        self.assertEqual(sum(counts.values()), WIDER_RAW_CHOICES + 1)

    def test_invalid_or_forbidden_completions_never_enter_the_root_row(self):
        for partial_row, guard in ((native_row(END_OF_CHARACTER, end=True), continuation_violation),
                                   (native_row(TRAILING_TEXT, ord('a')), continuation_violation),
                                   (native_row(END_OF_CHARACTER), lambda text: 'forbidden' if '鑄' in text else None)):
            with self.subTest(partial_row=partial_row[:3]):
                ranked = lambda prefix: partial_row if prefix[-1] == LEAD else self.model.ranked(prefix)
                model = self.model.predictor(self.front, guard=guard, ranked=ranked)
                self.assertNotIn(LEAD, dict(model.predict(self.prefix)))
                self.assertIsNone(model.predict(self.prefix + (LEAD,)))

    def test_tail_finishes_a_pending_character_before_rendering_a_sentence(self):
        predict = self.model.predictor(self.front).predict
        complete = sections.finish_section(self.model, self.prefix, (LEAD,), predict, strict_tail=True)
        self.assertEqual(self.model.render(complete), '鑄.')
        with self.assertRaisesRegex(ValueError, 'one forced continuation token'):
            sections.finish_section(self.model, self.prefix, (LEAD,),
                                    lambda _: ((END_OF_CHARACTER, codec.TOTAL // 2), (OTHER_END, codec.TOTAL // 2)),
                                    strict_tail=True)

    def test_four_byte_character_can_force_each_remaining_fragment(self):
        def ranked(prefix):
            if prefix[-1] == 0xf0:
                return native_row(0xa0)
            if prefix[-1] in (0xa0, 0x80):
                return native_row(0x80)
            return native_row(0xf0, ord('.'))

        group = (0xf0, 0xa0, 0x80, 0x80)
        for count in range(1, len(group)):
            fresh = self.model.predictor(self.front, ranked=ranked)
            self.assertEqual(fresh.predict(self.prefix + group[:count]), ((group[count], codec.TOTAL),))
        self.assertEqual(self.model.render(group), '𠀀')

    def test_independent_sectioned_receiver_recovers_and_authenticates_grouped_text(self):
        sender = self.model
        profile = bytes.fromhex(TRADITIONAL_SOURCE_GROUPED_UTF8_RULES_SHA256)
        envelope = frame(OPENINGS, profile)
        carrier = sections.encode(OPENINGS, envelope, SALT, profile, public_root, sender, strict_tail=True)
        self.assertIn('鑄', carrier)
        self.assertEqual(sections.decode(carrier, profile, public_root, Model(), verify, strict_tail=True), PAYLOAD)
        changed = carrier.replace('鑄', self.model.render((LEAD, OTHER_END)), 1)
        with self.assertRaisesRegex(ValueError, 'outside the frozen profile|Noncanonical visible section'):
            sections.decode(changed, profile, public_root, Model(), verify, strict_tail=True)


if __name__ == '__main__':
    unittest.main()
