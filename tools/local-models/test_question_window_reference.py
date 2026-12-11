from hashlib import sha256
import hmac
import unittest

from check_full_envelope import PUBLIC_KEY, SALT, public_root
from check_window_envelope import OPENINGS, PROFILE
from question_window_reference import QUESTION_RULES_SHA256, QUESTIONS_PER_SECTION, QuestionParagraphModel, QuestionWindowGrammar
from scene_window_reference import SceneParagraphModel, SceneWindowGrammar
import sectioned_reference as sections
from window_interval_reference import COMMA, PROMPTS, QUESTION, FirstTokenRanker, balanced_weights


class TestQuestionWindow(unittest.TestCase):
    def test_terminal_question_still_requires_its_answer(self):
        grammar = QuestionWindowGrammar()
        requested = []

        def logits(context, heads):
            requested.append(''.join(map(chr, context)))
            return dict.fromkeys(heads, 0)

        rank = FirstTokenRanker(lambda text: tuple(map(ord, text)), lambda tokens: ''.join(map(chr, tokens)), logits)
        model = QuestionParagraphModel(grammar, rank)
        beginning = grammar.ids['低头可见树林']
        question = grammar.ids['玻璃泛着光还能看清坡地吗']
        partial = (beginning, question)
        state, _, visible = grammar.follow(partial)
        self.assertFalse(grammar.endings[state])
        self.assertTrue(visible.endswith(QUESTION))
        self.assertTrue(model.render(partial).endswith(COMMA))
        prefix = sections.initial_tokens(OPENINGS[0], model)
        predict = model.without_earlier_clauses(())
        completed = sections.finish_section(model, prefix, partial, predict)
        self.assertEqual(completed[:2], partial)
        self.assertEqual(len(completed), 3)
        self.assertIn(completed[-1], grammar.edges[state])
        self.assertTrue(requested[0].endswith(PROMPTS[1]))
        text = model.render(prefix + completed)
        self.assertEqual(sections.parse_section(text, model)[2], completed)
        with self.assertRaises(ValueError):
            sections.parse_section(text.replace(QUESTION, COMMA), model)

    def test_full_frame_keeps_exact_openings_and_rejects_edited_questions(self):
        message_bytes = sections.ENVELOPE_BYTES - 32
        message = bytes(range(message_bytes))
        profile = sha256(PROFILE + bytes.fromhex(QUESTION_RULES_SHA256)).digest()

        def tag(value, salt, selected, context):
            return hmac.digest(PUBLIC_KEY, selected + salt + context + value, 'sha256')

        def authenticate(envelope, salt, selected, context):
            value, mac = envelope[:message_bytes], envelope[message_bytes:]
            if hmac.compare_digest(mac, tag(value, salt, selected, context)):
                return value

        sender = QuestionParagraphModel(QuestionWindowGrammar(), balanced_weights)
        frame = message + tag(message, SALT, profile, sections.envelope_context(OPENINGS))
        carrier = sections.encode(OPENINGS, frame, SALT, profile, public_root, sender,
                                  section_predictor=sender.without_earlier_clauses)
        receiver = QuestionParagraphModel(QuestionWindowGrammar(), balanced_weights)
        self.assertIn(QUESTION, carrier)
        self.assertEqual(sections.decode(carrier, profile, public_root, receiver, authenticate,
                                         section_predictor=receiver.without_earlier_clauses), message)
        for index, block in enumerate(carrier.split(sections.SECTION_BREAK)):
            path = block if index == 0 else sections.HEADING + block
            opening, _, _ = sections.parse_section(path, receiver)
            self.assertEqual(opening, OPENINGS[index])
            self.assertLessEqual(block.count(QUESTION), QUESTIONS_PER_SECTION)
        with self.assertRaises(ValueError):
            sections.decode(carrier.replace(QUESTION, COMMA, 1), profile, public_root, receiver, authenticate,
                            section_predictor=receiver.without_earlier_clauses)
        old = SceneParagraphModel(SceneWindowGrammar(), balanced_weights)
        with self.assertRaises(ValueError):
            sections.decode(carrier, profile, public_root, old, authenticate, section_predictor=old.without_earlier_clauses)


if __name__ == '__main__':
    unittest.main()
