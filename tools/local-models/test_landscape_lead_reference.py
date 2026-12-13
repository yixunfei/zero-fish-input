from hashlib import sha256
from pathlib import Path
import unittest
from unittest.mock import patch

import compact_answer_reference as compact
import context_question_reference as context
from interval_reference import CarrierCapacityError
import landscape_lead_reference as study
import landscape_reference as landscape
from reference.synthetic_rows import Replay, ROW
from test_focused_question_reference import document
from test_landscape_reference import LandscapeRows, REPLIES, SOURCES
from test_locked_answer_reference import PublicRows
from test_sectioned_reference import SALT, public_root


class LandscapeLeadTest(unittest.TestCase):
    def test_real_replies_keep_all_eight_subjects_but_switch_from_wheat_to_rice(self):
        path = Path(__file__).parent / 'fixtures' / 'landscape-lead-rejected-v1.txt'
        text = path.read_text(encoding='utf8')
        self.assertEqual(sha256(text.encode()).hexdigest(), 'c0680a455363069dcc705461a230f3d5743deedfe84529497ba344422768d908')
        sources = tuple(context.receiver_cues(text))
        replies = [block.partition(context.PARAGRAPH_BREAK)[2] for block in text.split(context.SECTION_BREAK)]
        leads = tuple(reply.partition('。')[0] + '。' for reply in replies)
        self.assertEqual((sum(map(len, leads)), sum(map(len, replies))), (173, 761))
        study.preflight(sources, leads)
        self.assertEqual(landscape.review(text, sources), ())
        self.assertEqual(study.review(text, sources), ((8, 'new-crop'),))
        with self.assertRaisesRegex(ValueError, 'Flagged landscape continuation'):
            study.check_candidate(text, Replay(), sources, leads)
        bad = (*leads[:-1], '麦穗和稻穗都低下了头。')
        with self.assertRaisesRegex(ValueError, 'Flagged landscape lead'):
            study.encode(sources, bad, Replay(), SALT, self.fail, self.fail)
        both = text.replace('暮色里的麦田', '暮色里的麦田与稻田')
        self.assertEqual(study.review(both, tuple(context.receiver_cues(both))), ())

    def test_visible_leads_never_count_towards_transport_capacity(self):
        class ShortRows(Replay):
            def raw_prediction(self, tokens):
                reply = self.render(tokens).rsplit(context.ASSISTANT, 1)[1]
                rest = reply.partition('。')[2]
                if not rest:
                    return LandscapeRows.forced('风')
                if rest == '风':
                    return LandscapeRows.forced('。')
                return ('end=1', *ROW[1:])

        with self.assertRaisesRegex(CarrierCapacityError, 'All public sections exhausted'):
            study.encode(SOURCES, REPLIES, ShortRows(), SALT, public_root, lambda _: compact.HEADER + bytes(86))

    def test_reject_bad_visible_leads_before_sealing_or_prediction(self):
        for bad in ('秋意渐浓。', '没有山水。', '山水与林木相依。', '山水相依。浮云飘过。',
                    '山水相依，枝头还挂着雨珠，枝头还挂着雨珠。'):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                study.encode(SOURCES, (bad, *REPLIES[1:]), Replay(), SALT, self.fail, self.fail)
        model = Replay()
        model.plain_profile = bytes(32)
        with self.assertRaises(ValueError):
            study.encode(SOURCES, REPLIES, model, SALT, self.fail, self.fail)
        with self.assertRaises(ValueError):
            study.decode(document(SOURCES, tuple(r + '风吹过。' for r in REPLIES)), model, self.fail, self.fail)

    def test_boundaries_and_cross_section_review_survive_the_lead(self):
        replies = tuple(lead + '风吹过。' for lead in REPLIES)
        good = document(SOURCES, replies)
        study.check_candidate(good, Replay(), SOURCES, REPLIES)
        for rest in (REPLIES[0], '没有山水。', '芦苇摇曳。', '山间的树叶轻轻颤动，山间的树叶轻轻颤动。'):
            with self.subTest(rest=rest), self.assertRaises(ValueError):
                study.check_candidate(document(SOURCES, (REPLIES[0] + rest, *replies[1:])), Replay(), SOURCES, REPLIES)
        with self.assertRaises(ValueError):
            study.check_candidate(good.replace(REPLIES[0], '山水相依。'), Replay(), SOURCES, REPLIES)
        check = study.guard(SOURCES[0] + REPLIES[0])
        self.assertEqual(check(REPLIES[0]), 'copied-lead')
        self.assertEqual(check('“山水”'), 'landscape-aside')

    def test_only_visible_questions_and_leads_needed_for_independent_replay(self):
        self.assertEqual(study.PROFILE.hex(), '86d478bf8b903f007581685f96cae45ad1230128642afc353a9e899c3f3d886b')
        wire = compact.HEADER + bytes(range(86))
        bindings = []

        def seal(binding):
            bindings.append(binding)
            return wire

        def authenticate(binding, received):
            if bindings == [binding] and received == wire:
                return b'public'

        text = study.encode(iter(SOURCES), iter(REPLIES), PublicRows(), SALT, public_root, seal)
        reader = Replay()
        with patch.object(landscape, 'review', side_effect=AssertionError):
            self.assertEqual(study.decode(text, reader, public_root, authenticate), b'public')
        self.assertEqual(reader.prompts, [
            context.SYSTEM + study.STYLE + context.USER + prompt + context.ASSISTANT + lead
            for prompt, lead in zip(context.cues(SOURCES).values(), REPLIES, strict=True)
        ])
        for before, after in (('林青', '林红'), ('14:20', '15:20'), ('example.org/a', 'example.org/b'),
                              (REPLIES[0], '山水相依。')):
            with self.subTest(before=before), self.assertRaisesRegex(ValueError, 'authentication failed'):
                study.decode(text.replace(before, after, 1), Replay(), public_root, authenticate)
        with self.assertRaises(ValueError):
            study.decode(text, Replay(), lambda _: bytes(32), self.fail)
        with self.assertRaises(ValueError):
            compact.decode_fixture(text, Replay(), public_root, self.fail)
