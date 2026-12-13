from hashlib import sha256
import json
from pathlib import Path
import unittest

import compact_answer_reference as compact
import context_question_reference as context
from interval_reference import CarrierCapacityError
import landscape_reference as landscape
from reference.synthetic_rows import ROW, Replay
from test_focused_question_reference import document
from test_sectioned_reference import SALT, public_root


SUBJECTS = ('山水', '林木', '浮云', '荷叶', '芦苇', '沙丘', '秋霜', '溪流')
SOURCES = tuple(f'## {subject}小景\n林青于14:20发布在 https://example.org/a 。画里有“{subject}”。怎样描写{subject}呢？'
                for subject in SUBJECTS)
REPLIES = tuple(f'{subject}映入眼帘。' for subject in SUBJECTS)


class LandscapeRows(Replay):
    """Start each synthetic reply with its visible subject, followed by the four-choice fixture."""

    def raw_prediction(self, tokens):
        prompt, reply = self.render(tokens).rsplit(context.ASSISTANT, 1)
        subject = landscape.SUBJECT.search(prompt)[1]
        if len(reply) >= len(subject):
            return ROW
        return self.forced(subject[len(reply)])

    @staticmethod
    def forced(character):
        return ('end=0', f'{ord(character)}=0', *(f'{token}=-20' for token in range(33, 96)))

    def replay_rows(self, first, tokens):
        self.prompts.append(self.render(tokens[:first + 1]))
        return (self.raw_prediction(tokens[:i + 1]) for i in range(first, len(tokens)))


class LandscapeTest(unittest.TestCase):
    def test_short_complete_replies_never_return_a_partial_carrier(self):
        class ShortRows(LandscapeRows):
            def raw_prediction(self, tokens):
                reply = self.render(tokens).rsplit(context.ASSISTANT, 1)[1]
                if len(reply) < 2:
                    return super().raw_prediction(tokens)
                if len(reply) == 2:
                    return self.forced('。')
                return ('end=1', *ROW[1:])

        with self.assertRaisesRegex(CarrierCapacityError, 'All public sections exhausted'):
            landscape.encode(SOURCES, ShortRows(), SALT, public_root, lambda _: compact.HEADER + bytes(86))

    def test_both_live_public_controls_omit_the_bamboo_subject(self):
        path = Path(__file__).parent / 'fixtures' / 'landscape-controls-v1.json'
        raw = path.read_text(encoding='utf8').encode()
        self.assertEqual(sha256(raw).hexdigest(), '76a8b766ef9dd7d3d2cd1e0e50f7e31220a4fee740dcf32f962232f35b42525d')
        controls = json.loads(raw)
        sources = tuple(context.receiver_cues(controls['ordinary']))
        self.assertEqual(landscape.cues(sources)[sources[5]], '竹林')
        for role, length in (('ordinary', 387), ('rewrite', 380)):
            text = controls[role]
            replies = [block.partition(context.PARAGRAPH_BREAK)[2] for block in text.split(context.SECTION_BREAK)]
            self.assertEqual(sum(map(len, replies)), length)
            self.assertIn((6, 'missing-subject'), landscape.review(text, sources))
            with self.assertRaises(ValueError):
                landscape.check_candidate(text, sources)

    def test_profile_and_receiver_use_visible_subjects_but_bind_all_original_facts(self):
        self.assertEqual(landscape.PROFILE.hex(), '99feddd71e13effcbce2a22d5d6f32fcfd6b25014d851a7ec17f3b776da4b347')
        wire = compact.HEADER + bytes(range(86))
        seen = []

        def seal(binding):
            seen.append(binding)
            return wire

        def authenticate(binding, recovered):
            if [binding] == seen and recovered == wire:
                return b'public'

        text = landscape.encode(iter(SOURCES), LandscapeRows(), SALT, public_root, seal)
        receiver = LandscapeRows()
        self.assertEqual(landscape.decode(text, receiver, public_root, authenticate), b'public')
        self.assertEqual(receiver.prompts, [context.SYSTEM + landscape.STYLE + context.USER + prompt + context.ASSISTANT
                                            for prompt in context.cues(SOURCES).values()])
        for before, after in (('林青', '林红'), ('14:20', '14:21'), ('example.org/a', 'example.org/b'),
                              ('山水小景', '清晨小景')):
            with self.subTest(before=before), self.assertRaisesRegex(ValueError, 'authentication failed'):
                landscape.decode(text.replace(before, after, 1), LandscapeRows(), public_root, authenticate)
        with self.assertRaises(ValueError):
            landscape.decode(text, LandscapeRows(), lambda _: bytes(32), self.fail)
        with self.assertRaises(ValueError):
            compact.decode_context(text, LandscapeRows(), public_root, self.fail)

    def test_reject_ambiguous_prompts_and_wrong_model_before_derivation_or_prediction(self):
        for changed in ('山水', '“山”', '“浮云”', '“山水”与“山水”', '“山水”与林木', '“山水””', '“山水花鸟山水花鸟图”'):
            sources = (SOURCES[0].replace('“山水”', changed), *SOURCES[1:])
            reader = LandscapeRows()
            with self.subTest(changed=changed), self.assertRaises(ValueError):
                landscape.encode(sources, reader, SALT, self.fail, self.fail)
            with self.assertRaises(ValueError):
                landscape.decode(document(sources, REPLIES), reader, self.fail, self.fail)
            self.assertEqual(reader.prompts, [])
        reader = LandscapeRows()
        reader.plain_profile = bytes(32)
        with self.assertRaises(ValueError):
            landscape.decode(document(SOURCES, REPLIES), reader, self.fail, self.fail)
        with self.assertRaises(ValueError):
            landscape.encode(SOURCES, reader, SALT, self.fail, self.fail)
        self.assertEqual(reader.prompts, [])

    def test_sender_flags_missing_or_conflicting_subjects_and_reused_clauses(self):
        landscape.check_candidate(document(SOURCES, REPLIES), SOURCES)
        for first, reason in (('落日余晖。', 'missing-subject'), ('没有山水。', 'possible-negation'),
                              ('山水和浮云。', 'other-subject'), ('“山水”相依。', 'landscape-aside'),
                              ('山水相依，风过枝头微微颤动，风过枝头微微颤动。', 'repeated-clause')):
            text = document(SOURCES, (first, *REPLIES[1:]))
            self.assertIn((1, reason), landscape.review(text, SOURCES))
            with self.assertRaises(ValueError):
                landscape.check_candidate(text, SOURCES)
        text = document(SOURCES, tuple(reply + '细雨笼罩着大地。' for reply in REPLIES))
        self.assertEqual(landscape.review(text, SOURCES), tuple((n, 'repeated-clause') for n in range(2, 9)))
        with self.assertRaises(ValueError):
            landscape.review(text.replace('林青', '林红'), SOURCES)
