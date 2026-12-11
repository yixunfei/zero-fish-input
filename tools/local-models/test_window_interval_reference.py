import hmac
import unittest

from check_full_envelope import PUBLIC_KEY, SALT, public_root
from check_window_envelope import OPENINGS, PROFILE, fixture_model
import sectioned_reference as sections
from window_interval_reference import (
    COMMA, LONG_CLAUSE_OPTIONS, LONG_CLAUSE_UNITS, STOP, FirstTokenRanker, LongClauseWindowGrammar,
    ParagraphWindowModel, VariedLongClauseWindowGrammar, balanced_weights, prepare_visible_rankings,
)


MESSAGE = bytes(range(sections.ENVELOPE_BYTES - 32))


def signature(message, salt, profile, context):
    return hmac.digest(PUBLIC_KEY, profile + salt + context + message, 'sha256')


def authenticate(envelope, salt, profile, context):
    message, tag = envelope[:-32], envelope[-32:]
    if hmac.compare_digest(tag, signature(message, salt, profile, context)):
        return message


class TestWindowInterval(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        context = sections.envelope_context(OPENINGS)
        payload = MESSAGE + signature(MESSAGE, SALT, PROFILE, context)
        cls.carrier = sections.encode(OPENINGS, payload, SALT, PROFILE, public_root, fixture_model())

    def test_fresh_receiver_recovers_complete_frame_and_facts(self):
        model = fixture_model()
        self.assertEqual(sections.decode(self.carrier, PROFILE, public_root, model, authenticate), MESSAGE)
        parts = self.carrier.split(sections.SECTION_BREAK)
        for index, part in enumerate(parts):
            visible = part if index == 0 else sections.HEADING + part
            opening, _, body = sections.parse_section(visible, model)
            self.assertEqual(opening, OPENINGS[index])
            self.assertEqual(len(body), len(set(body)))

    def test_unreviewed_changed_or_unfinished_clauses_fail(self):
        prefix, _, body = self.carrier.partition('\n\n')
        for altered in ('归还不用登记' + STOP + body, body.rstrip(STOP) + COMMA):
            with self.subTest(first=altered[:5]), self.assertRaises(ValueError):
                sections.decode(prefix + '\n\n' + altered, PROFILE, public_root, fixture_model(), authenticate)

    def test_repeated_clause_cannot_be_rendered(self):
        model = fixture_model()
        first = next(iter(model.grammar.edges[0]))
        with self.assertRaisesRegex(ValueError, 'Repeated'):
            model.render((first, first))

    def test_cross_section_exclusion_uses_only_visible_earlier_clauses(self):
        profile = signature(b'scoped fixture', SALT, PROFILE, b'')
        context = sections.envelope_context(OPENINGS)
        payload = MESSAGE + signature(MESSAGE, SALT, profile, context)
        sender = fixture_model()
        carrier = sections.encode(OPENINGS, payload, SALT, profile, public_root, sender,
                                  section_predictor=sender.without_earlier_clauses)
        receiver = fixture_model()
        self.assertEqual(sections.decode(carrier, profile, public_root, receiver, authenticate,
                                         section_predictor=receiver.without_earlier_clauses), MESSAGE)
        observed = set()
        for index, part in enumerate(carrier.split(sections.SECTION_BREAK)):
            visible = part if index == 0 else sections.HEADING + part
            _, _, body = sections.parse_section(visible, receiver)
            self.assertTrue(observed.isdisjoint(body))
            observed.update(body)

        with self.assertRaisesRegex(ValueError, 'scoped predictor or a replay backend'):
            sections.decode(carrier, profile, public_root, receiver, authenticate, replay=lambda *_: (),
                            section_predictor=receiver.without_earlier_clauses)

    def test_ranker_cannot_supply_tokens_outside_the_grammar_choice(self):
        def invalid_rank(opening, visible, options):
            _, first = balanced_weights(opening, visible, options)[0]
            return (*balanced_weights(opening, visible, options)[1:], (0, first))

        model = fixture_model(invalid_rank)
        with self.assertRaisesRegex(ValueError, 'changed the reviewed'):
            model.predict(sections.initial_tokens(OPENINGS[0], model))

    def test_anchor_preserves_relative_weights_across_native_queries(self):
        selected = []

        def logits(context, heads):
            selected.append(heads)
            best = max(heads)
            return {head: head - best for head in heads}

        def ranker():
            return FirstTokenRanker(lambda text: tuple(map(ord, text)),
                                    lambda tokens: ''.join(map(chr, tokens)), logits)

        choices = ((1, '屋檐抬起一角'), (2, '柳枝在风里摆动'), (3, '远处能看见桥'))
        staged = ranker()
        staged(OPENINGS[0], '', choices[:2])
        after_cache = staged(OPENINGS[0], '', choices)
        independent = ranker()(OPENINGS[0], '', choices)
        self.assertEqual(independent, after_cache)
        self.assertLess(len(selected[1]), len(selected[2]))

    def test_missing_native_token_score_fails_closed(self):
        rank = FirstTokenRanker(lambda text: tuple(map(ord, text)), lambda tokens: ''.join(map(chr, tokens)),
                                lambda *_: {})
        with self.assertRaisesRegex(ValueError, 'Unexpected model scores'):
            rank(OPENINGS[0], '', ((1, '柳枝在风里摆动'), (2, '远处能看见桥')))

    def test_prepared_paths_replay_same_rows_without_native_requeries(self):
        def make_ranker(selected):
            def logits(_, heads):
                selected.append(heads)
                return {head: (head % 99) - max(value % 99 for value in heads) for head in heads}

            return FirstTokenRanker(lambda text: tuple(map(ord, text)),
                                    lambda tokens: ''.join(map(chr, tokens)), logits)

        selected = []
        ranker = make_ranker(selected)
        model = fixture_model(ranker)
        prepare_visible_rankings(self.carrier, model.grammar, ranker)
        calls_after_preparation = len(selected)
        self.assertGreater(calls_after_preparation, 0)
        _, prefix, body = sections.parse_section(self.carrier.split(sections.SECTION_BREAK)[0], model)
        fresh = fixture_model(make_ranker([]))
        for offset in range(len(body)):
            path = prefix + body[:offset]
            self.assertEqual(model.predict(path), fresh.predict(path))
        self.assertEqual(calls_after_preparation, len(selected))

    def test_paragraph_layout_preserves_paths_and_authenticates_exact_boundaries(self):
        profile = signature(b'public paragraph layout', SALT, PROFILE, b'')
        payload = MESSAGE + signature(MESSAGE, SALT, profile, sections.envelope_context(OPENINGS))
        original_model = fixture_model()
        paragraph_model = ParagraphWindowModel(original_model.grammar, balanced_weights)
        original = sections.encode(OPENINGS, payload, SALT, profile, public_root, original_model)
        formatted = sections.encode(OPENINGS, payload, SALT, profile, public_root, paragraph_model)
        parts = formatted.split(sections.SECTION_BREAK)
        self.assertEqual(len(parts), 4)
        self.assertTrue(all(len(part.split('\n\n')) > 2 for part in parts))
        for before, after in zip(original.split(sections.SECTION_BREAK), parts, strict=True):
            opening, separator, body = after.partition('\n\n')
            self.assertEqual(opening + separator + body.replace(STOP + '\n\n', STOP), before)
        self.assertEqual(sections.decode(formatted, profile, public_root, paragraph_model, authenticate), MESSAGE)
        opening, separator, body = parts[0].partition('\n\n')
        edited = sections.SECTION_BREAK.join((opening + separator + body.replace(STOP + '\n\n', STOP, 1),
                                            *parts[1:]))
        with self.assertRaisesRegex(ValueError, 'Noncanonical visible'):
            sections.decode(edited, profile, public_root, paragraph_model, authenticate)
        with self.assertRaises(ValueError):
            sections.decode(formatted, profile, public_root, original_model, authenticate)

    def test_wide_rows_prefer_longer_phrases_but_keep_required_follow_ups(self):
        grammar = LongClauseWindowGrammar()
        initial = grammar.allowed(0, set(), 0)
        self.assertGreater(len(initial), 16)
        self.assertLessEqual(len(initial), LONG_CLAUSE_OPTIONS)
        self.assertTrue(all(len(grammar.word(token)) >= LONG_CLAUSE_UNITS for token in initial))
        self.assertEqual(max(len(grammar.allowed(index, set(), 0)) for index, ending in enumerate(grammar.endings) if ending),
                         LONG_CLAUSE_OPTIONS)
        state = next(index for index, ending in enumerate(grammar.endings) if not ending and len(grammar.edges[index]) < 16)
        self.assertEqual(grammar.allowed(state, set(), 0), tuple(grammar.edges[state]))

    def test_longer_clause_profile_recovers_the_complete_frame(self):
        profile = signature(b'public longer clause fixture', SALT, PROFILE, b'')
        payload = MESSAGE + signature(MESSAGE, SALT, profile, sections.envelope_context(OPENINGS))
        sender = ParagraphWindowModel(LongClauseWindowGrammar(), balanced_weights)
        carrier = sections.encode(OPENINGS, payload, SALT, profile, public_root, sender,
                                  section_predictor=sender.without_earlier_clauses)
        receiver = ParagraphWindowModel(LongClauseWindowGrammar(), balanced_weights)
        self.assertEqual(sections.decode(carrier, profile, public_root, receiver, authenticate,
                                         section_predictor=receiver.without_earlier_clauses), MESSAGE)

    def test_varied_choices_use_earlier_visible_history_and_keep_required_follow_ups(self):
        grammar = VariedLongClauseWindowGrammar()
        history = tuple(grammar.ids.values())[::96]
        used = frozenset(history)
        repeated = frozenset().union(*(grammar.fourgrams[token] for token in used))

        def choose(state, seen):
            return grammar.allowed(state, seen, 0, preserve_follow_up=True)

        def overlap(row):
            return sum(len(grammar.fourgrams[token] & repeated) for token in row) / len(row)

        varied = choose(0, used)
        self.assertEqual(varied, choose(0, tuple(reversed(history))))
        self.assertNotEqual(varied, choose(0, frozenset()))
        self.assertTrue(used.isdisjoint(varied))
        wider = LongClauseWindowGrammar()
        choices = wider.allowed(0, used, 0, preserve_follow_up=True)
        self.assertLess(overlap(varied), overlap(choices))
        for state, ending in enumerate(grammar.endings):
            if not ending:
                self.assertEqual(choose(state, used), wider.allowed(state, used, 0, preserve_follow_up=True))

    def test_varied_profile_recovers_the_complete_frame_from_visible_sections(self):
        profile = signature(b'public varied clause fixture', SALT, PROFILE, b'')
        payload = MESSAGE + signature(MESSAGE, SALT, profile, sections.envelope_context(OPENINGS))
        sender = ParagraphWindowModel(VariedLongClauseWindowGrammar(), balanced_weights)
        carrier = sections.encode(OPENINGS, payload, SALT, profile, public_root, sender,
                                  section_predictor=sender.without_earlier_clauses)
        receiver = ParagraphWindowModel(VariedLongClauseWindowGrammar(), balanced_weights)
        self.assertEqual(sections.decode(carrier, profile, public_root, receiver, authenticate,
                                         section_predictor=receiver.without_earlier_clauses), MESSAGE)
        with self.assertRaises(ValueError):
            sections.decode(carrier, profile, public_root, receiver, authenticate)


if __name__ == '__main__':
    unittest.main()
