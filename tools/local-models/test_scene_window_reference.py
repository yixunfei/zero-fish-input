import hmac
import unittest

from check_full_envelope import PUBLIC_KEY, SALT, public_root
from check_window_envelope import OPENINGS, PROFILE
import sectioned_reference as sections
from scene_window_reference import ALL_SCENES, SCENE_RULES_SHA256, SceneParagraphModel, SceneWindowGrammar, scene_mask
from window_interval_reference import ParagraphWindowModel, balanced_weights


class TestSceneWindow(unittest.TestCase):
    def test_scene_choices_keep_related_grammar_and_reject_a_foreign_location(self):
        grammar = SceneWindowGrammar()
        model = SceneParagraphModel(grammar, balanced_weights)
        opening = sections.initial_tokens(OPENINGS[0], model)
        first = grammar.ids['低头可见树林']
        related = grammar.ids['反光里看不清坡地']
        foreign = grammar.ids['窗框挡着堤坝']
        state = grammar.edges[0][first]
        self.assertIn(foreign, grammar.edges[state])
        current = scene_mask(grammar.word(first))
        self.assertNotEqual(current, ALL_SCENES)
        candidates = grammar.scene_options(state, {first}, 1, current, preserve_follow_up=True)
        self.assertTrue(candidates)
        self.assertNotIn(foreign, candidates)
        self.assertTrue(all(grammar.clause_scenes[token] & current for token in candidates))
        self.assertTrue(model.render(opening + (first, related)).endswith(grammar.word(related) + '，'))
        with self.assertRaisesRegex(ValueError, 'paragraph location'):
            model.render(opening + (first, foreign))

    def test_full_public_frame_and_exact_paragraph_boundaries(self):
        width = sections.ENVELOPE_BYTES - 32
        data = bytes(range(width))
        profile = hmac.digest(PROFILE, bytes.fromhex(SCENE_RULES_SHA256), 'sha256')

        def tag(flavor, salt, context, value):
            return hmac.digest(PUBLIC_KEY, flavor + salt + context + value, 'sha256')

        def authenticate(envelope, salt, flavor, context):
            value, mac = envelope[:width], envelope[width:]
            if hmac.compare_digest(mac, tag(flavor, salt, context, value)):
                return value

        sender = SceneParagraphModel(SceneWindowGrammar(), balanced_weights)
        frame = data + tag(profile, SALT, sections.envelope_context(OPENINGS), data)
        carrier = sections.encode(OPENINGS, frame, SALT, profile, public_root, sender,
                                  section_predictor=sender.without_earlier_clauses)
        receiver = SceneParagraphModel(SceneWindowGrammar(), balanced_weights)
        self.assertEqual(sections.decode(carrier, profile, public_root, receiver, authenticate,
                                         section_predictor=receiver.without_earlier_clauses), data)
        pieces = carrier.split(sections.SECTION_BREAK)
        observed = set()
        for index, piece in enumerate(pieces):
            visible = piece if index == 0 else sections.HEADING + piece
            opening, _, path = sections.parse_section(visible, receiver)
            self.assertEqual(opening, OPENINGS[index])
            self.assertTrue(observed.isdisjoint(path))
            observed.update(path)
        self.assertGreater(len(observed), 100)
        before, after = pieces[0].split('。\n\n', 1)
        with self.assertRaises(ValueError):
            sections.decode(sections.SECTION_BREAK.join((before + '。' + after, *pieces[1:])), profile, public_root,
                            receiver, authenticate, section_predictor=receiver.without_earlier_clauses)
        old = ParagraphWindowModel(SceneWindowGrammar(), balanced_weights)
        with self.assertRaises(ValueError):
            sections.decode(carrier, profile, public_root, old, authenticate,
                            section_predictor=old.without_earlier_clauses)


if __name__ == '__main__':
    unittest.main()
