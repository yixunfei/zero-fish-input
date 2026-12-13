from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import compact_answer_reference as compact
import drawing_study_reference as study
import landscape_reference as landscape
from test_context_question_reference import SOURCES
from test_landscape_reference import SOURCES as LANDSCAPES
from carrier_corpus_audit import (AUTHORED_LAYOUT, WINDOW_LAYOUT, corpus, echoed_sections, evaluate, plan, proportion,
                                  surface_scores)


PROFILE = 'a' * 64
CARRIER = '窗外有石桥，树枝轻轻摇动。'
ORDINARY = '岸旁立着一排树；风从枝叶间穿过。'
REWRITE = '风吹过石桥，河面上起了微波。'
TITLES = tuple(f'古桥的{detail}' for detail in '风雨春秋晨光水影')


class TestCarrierCorpusAudit(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.manifest = self.root / 'manifest.json'

    @staticmethod
    def pair(split, source, theme, suffix, *, opening=None, ordinary=ORDINARY, titles=None):
        case = {'split': split, 'id': split, 'source_group': source, 'template_group': theme,
                'payload_bytes': 25, 'envelope_bytes': 162}
        payloads = {}
        front = opening or source
        headings = titles if titles is not None else tuple(f'练习{index}' for index in range(4))
        for role, text in (('carrier', CARRIER), ('ordinary', ordinary), ('rewrite', REWRITE)):
            doc = '\n\n'.join(f'## {title}\n公开说明{front}{index}。\n\n{text}{suffix}。'
                              for index, title in enumerate(headings, 1))
            name = f'{split}-{role}.txt'
            raw = doc.encode('utf-8')
            case[role] = {'name': name, 'sha256': sha256(raw).hexdigest()}
            payloads[name] = raw
        return case, payloads

    def write_manifest(self, *cases, layout=None):
        manifest = {'version': 1, 'profile': PROFILE, 'language': 'zh', 'cases': cases}
        if layout is not None:
            manifest['layout'] = layout
        self.manifest.write_text(json.dumps(manifest), encoding='utf-8')

    def write_files(self, payloads):
        for name, raw in payloads.items():
            (self.root / name).write_bytes(raw)

    def compact_manifest(self, held, *, calibration=SOURCES, **overrides):
        cases = []
        for split, openings in (('calibration', calibration), ('holdout', held)):
            case, _ = self.pair(split, split, split, '')
            case['envelope_bytes'] = 88
            for role, text in (('carrier', CARRIER), ('ordinary', ORDINARY), ('rewrite', REWRITE)):
                raw = '\n\n'.join(f'{opening}\n\n{text}风吹过石桥。' for opening in openings).encode()
                case[role]['sha256'] = sha256(raw).hexdigest()
                (self.root / case[role]['name']).write_bytes(raw)
            cases.append(case)
        data = {'version': 1, 'profile': compact.CONTEXT_PROFILE.hex(), 'language': 'zh',
                'layout': AUTHORED_LAYOUT, 'cases': cases} | overrides
        self.manifest.write_text(json.dumps(data), encoding='utf-8')
        return data

    def test_landscape_requires_quoted_subjects_and_independent_prompts(self):
        profile = landscape.PROFILE.hex()
        held = tuple(s.replace('呢？', '？') for s in LANDSCAPES)
        self.compact_manifest(held, profile=profile)
        with self.assertRaisesRegex(ValueError, 'quoted landscape subject'):
            plan(self.manifest, self.root)
        self.compact_manifest(held, profile=profile, calibration=LANDSCAPES)
        frozen = plan(self.manifest, self.root)
        report = evaluate(self.manifest, self.root, frozen)
        self.assertNotIn(report['holdout'][0]['prompt_sha256'], frozen['calibration_prompts'])
        shared = LANDSCAPES[0].replace('14:20', '13:00')
        self.compact_manifest((shared, *held[1:]), profile=profile, calibration=LANDSCAPES)
        with self.assertRaisesRegex(ValueError, 'prompts are reused across'):
            evaluate(self.manifest, self.root, plan(self.manifest, self.root))

    def test_compact_sizes_match_payload_buckets_and_only_the_bound_layout(self):
        held = tuple(s.replace('？', '呢？') for s in SOURCES)
        data = self.compact_manifest(held)
        for size, wire in ((1, 88), (28, 88), (29, 152), (92, 152), (93, 216), (156, 216)):
            data['cases'][1].update(payload_bytes=size, envelope_bytes=wire)
            self.manifest.write_text(json.dumps(data), encoding='utf-8')
            frozen = plan(self.manifest, self.root)
            report = evaluate(self.manifest, self.root, frozen)
            row = report['holdout'][0]
            self.assertEqual(row['wire_partition'], list(compact.partition(wire, compact.PARTS)))
            self.assertNotIn(row['prompt_sha256'], frozen['calibration_prompts'])
        for size, wire in ((0, 88), (25, 162), (29, 88), (92, 216), (93, 152), (157, 216)):
            for case in data['cases']:
                case.update(payload_bytes=size, envelope_bytes=wire)
            self.manifest.write_text(json.dumps(data), encoding='utf-8')
            with self.subTest(size=size, wire=wire), self.assertRaises(ValueError):
                corpus(self.manifest)
        for override in (dict(profile=PROFILE), dict(profile=compact.PROFILE.hex()), dict(layout=WINDOW_LAYOUT),
                         dict(part_bytes=list(reversed(compact.PARTS)))):
            self.compact_manifest(held, **override)
            with self.assertRaises(ValueError):
                corpus(self.manifest)

    def test_compact_rejects_reordered_prompts_with_new_headings_and_introductory_facts(self):
        held = tuple(s.replace('\n', '篇\n上午有雨。') for s in reversed(SOURCES))
        data = self.compact_manifest(held)
        with self.assertRaisesRegex(ValueError, 'prompts are reused across'):
            evaluate(self.manifest, self.root, plan(self.manifest, self.root))
        data['cases'][1]['split'] = 'calibration'
        other = self.pair('holdout', '乙', '插图', '空气清新')[0]
        other.update(id='third', envelope_bytes=88)
        data['cases'].append(other)
        self.manifest.write_text(json.dumps(data), encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'prompts are reused within'):
            plan(self.manifest, self.root)

    def test_changed_document_with_one_shared_prompt_is_not_independent(self):
        held = [s.replace('？', '呢？') for s in SOURCES]
        held[3] = SOURCES[3].replace('\n', '篇\n上午有雨。')
        data = self.compact_manifest(tuple(reversed(held)), profile=study.PROFILE.hex())
        frozen = plan(self.manifest, self.root)
        with self.assertRaisesRegex(ValueError, 'prompts are reused across'):
            evaluate(self.manifest, self.root, frozen)
        data['cases'][1]['split'] = 'calibration'
        other = self.pair('holdout', '乙', '插图', '空气清新')[0]
        other.update(id='third', envelope_bytes=88)
        data['cases'].append(other)
        self.manifest.write_text(json.dumps(data), encoding='utf-8')
        with self.assertRaisesRegex(ValueError, 'prompts are reused within'):
            plan(self.manifest, self.root)

    def test_compact_requires_complete_visible_questions(self):
        self.compact_manifest(tuple(s.replace('？', '。') for s in SOURCES))
        with self.assertRaisesRegex(ValueError, 'question'):
            evaluate(self.manifest, self.root, plan(self.manifest, self.root))

    def test_evaluation_checks_frozen_calibration_before_accessing_holdout(self):
        first, files = self.pair('calibration', '甲', '草图', '日光清亮')
        second, _ = self.pair('holdout', '乙', '插图', '空气清新')
        self.write_manifest(first, second)
        self.write_files(files)
        frozen = plan(self.manifest, self.root)
        for changes in ({'thresholds': frozen['thresholds'] | {'fourgram_reuse': 99999}},
                        {'calibration_openings': [PROFILE]}, {'version': True}):
            with self.assertRaisesRegex(ValueError, 'Calibration'):
                evaluate(self.manifest, self.root, frozen | changes)

    def test_calibration_reads_only_its_split_and_reports_rewrite_separately(self):
        calibration, files = self.pair('calibration', '甲', '草图', '日光清亮')
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新')
        self.write_manifest(calibration, holdout)
        self.write_files(files)
        frozen = plan(self.manifest, self.root)
        self.assertEqual(frozen['selected_detector'], 'comma_stop_only')
        self.assertEqual(frozen.pop('layout'), WINDOW_LAYOUT)
        self.write_files(held_files)
        report = evaluate(self.manifest, self.root, frozen)
        self.assertEqual(report['layout'], WINDOW_LAYOUT)
        values = report['holdout_rates']['comma_stop_only']
        self.assertEqual([values[role]['count'] for role in ('carrier', 'ordinary', 'rewrite')], [1, 0, 1])
        self.assertFalse(report['enough_pairs'])
        self.assertFalse(report['selected_operating_point_within_limits'])
        self.assertEqual(report['holdout'][0]['envelope_bytes'], 162)
        self.assertEqual(report['holdout'][0]['payload_bytes'], 25)
        self.assertGreater(values['ordinary']['wilson_95'][1], .5)

    def test_reject_source_or_template_overlap_and_unlocked_corpus(self):
        calibration, files = self.pair('calibration', '甲', '草图', '日光清亮')
        for source, theme in (('甲', '插图'), ('乙', '草图')):
            holdout, _ = self.pair('holdout', source, theme, '空气清新')
            self.write_manifest(calibration, holdout)
            with self.assertRaisesRegex(ValueError, 'may not cross splits'):
                plan(self.manifest, self.root)
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新')
        self.write_manifest(calibration, holdout)
        self.write_files(files | held_files)
        frozen = plan(self.manifest, self.root)
        with self.manifest.open('a', encoding='utf-8') as stream:
            stream.write('\n')
        with self.assertRaisesRegex(ValueError, 'exact corpus'):
            evaluate(self.manifest, self.root, frozen)

    def test_reject_reused_opening_and_unmatched_body_length(self):
        calibration, files = self.pair('calibration', '甲', '草图', '日光清亮', opening='一')
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新', opening='一')
        self.write_manifest(calibration, holdout)
        self.write_files(files | held_files)
        with self.assertRaisesRegex(ValueError, 'document is reused'):
            evaluate(self.manifest, self.root, plan(self.manifest, self.root))
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新', ordinary=ORDINARY * 4)
        self.write_manifest(calibration, holdout)
        self.write_files(held_files)
        with self.assertRaisesRegex(ValueError, 'match total body length'):
            evaluate(self.manifest, self.root, plan(self.manifest, self.root))

    def test_verbatim_echo_excludes_headings_partial_matches_and_opening_only_sections(self):
        openings = ('## 標題\n本文原句。',) * 5
        bodies = ('', '標題', '本文原句', '解說。本文原句。後文。', '本文原句。本文原句。')
        self.assertEqual(echoed_sections(openings, bodies), [4, 5])
        with self.assertRaises(ValueError):
            echoed_sections(openings, bodies[:-1])

    def test_echoed_cases_remain_in_the_cohort_and_controls_are_measured_separately(self):
        calibration, files = self.pair('calibration', '甲', '草图', '公开说明甲1。', titles=TITLES)
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新', titles=TITLES)
        name = holdout['carrier']['name']
        start = '公开说明乙5。\n\n'
        held_files[name] = held_files[name].replace((start + CARRIER).encode(),
                                                    (start + '公开说明乙5。风吹过石桥。').encode())
        holdout['carrier']['sha256'] = sha256(held_files[name]).hexdigest()
        self.write_manifest(calibration, holdout, layout=AUTHORED_LAYOUT)
        self.write_files(files)
        frozen = plan(self.manifest, self.root)
        self.assertEqual(frozen['calibration_echo_rates']['ordinary']['count'], 1)
        self.write_files(held_files)
        report = evaluate(self.manifest, self.root, frozen)
        self.assertEqual(report['holdout_pairs'], 1)
        self.assertEqual(report['holdout'][0]['echoed_sections'], {'carrier': [5], 'ordinary': [], 'rewrite': []})
        self.assertEqual(report['holdout_echo_rates']['carrier'], proportion(1, 1))
        self.assertEqual(report['holdout_echo_rates']['ordinary'], proportion(0, 1))

    def test_authored_layout_freezes_sources_and_rejects_a_different_plan_layout(self):
        calibration, files = self.pair('calibration', '甲', '草图', '日光清亮', titles=TITLES)
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新', titles=TITLES)
        self.write_manifest(calibration, holdout, layout=AUTHORED_LAYOUT)
        self.write_files(files)
        frozen = plan(self.manifest, self.root)
        self.assertEqual(frozen['layout'], AUTHORED_LAYOUT)
        self.assertEqual(len(frozen['calibration_sources']), 1)
        self.write_files(held_files)
        report = evaluate(self.manifest, self.root, frozen)
        self.assertEqual(report['layout'], AUTHORED_LAYOUT)
        self.assertNotIn(report['holdout'][0]['source_sha256'], frozen['calibration_sources'])
        self.assertFalse(report['enough_pairs'])
        with self.assertRaisesRegex(ValueError, 'exact corpus'):
            evaluate(self.manifest, self.root, frozen | {'layout': WINDOW_LAYOUT})
        with self.assertRaisesRegex(ValueError, 'missing distinct calibration sources'):
            evaluate(self.manifest, self.root, frozen | {'calibration_sources': []})

    def test_authored_layout_rejects_a_mixed_control_and_an_edited_opening(self):
        calibration, files = self.pair('calibration', '甲', '草图', '日光清亮', titles=TITLES)
        holdout, _ = self.pair('holdout', '乙', '插图', '空气清新', titles=TITLES)
        ordinary = calibration['ordinary']
        original = files[ordinary['name']].decode('utf-8')
        four_sections = '\n\n## '.join(original.split('\n\n## ', 4)[:4])
        for altered, expected in ((four_sections, '8 sections'),
                                  (original.replace('公开说明甲', '公开说明乙', 1), 'preserve openings'),
                                  (original.replace(TITLES[1], TITLES[0], 1), 'distinct authored public section titles')):
            with self.subTest(expected=expected):
                raw = altered.encode('utf-8')
                ordinary['sha256'] = sha256(raw).hexdigest()
                self.write_files(files | {ordinary['name']: raw})
                self.write_manifest(calibration, holdout, layout=AUTHORED_LAYOUT)
                with self.assertRaisesRegex(ValueError, expected):
                    plan(self.manifest, self.root)

    def test_authored_layout_rejects_reused_source_even_after_retitling(self):
        calibration, files = self.pair('calibration', '甲', '草图', '日光清亮', opening='同一份', titles=TITLES)
        retitled = tuple(title.replace('古桥', '石桥') for title in TITLES)
        holdout, held_files = self.pair('holdout', '乙', '插图', '空气清新', opening='同一份', titles=retitled)
        for role in ('carrier', 'ordinary', 'rewrite'):
            file = holdout[role]['name']
            blocks = held_files[file].decode('utf-8').removeprefix('## ').split('\n\n## ')
            held_files[file] = ('## ' + '\n\n## '.join(reversed(blocks))).encode('utf-8')
            holdout[role]['sha256'] = sha256(held_files[file]).hexdigest()
        self.write_manifest(calibration, holdout, layout=AUTHORED_LAYOUT)
        self.write_files(files | held_files)
        with self.assertRaisesRegex(ValueError, 'source paragraphs are reused across splits'):
            evaluate(self.manifest, self.root, plan(self.manifest, self.root))

    def test_authored_manifest_rejects_wrong_frame_size_and_unknown_layout(self):
        calibration, _ = self.pair('calibration', '甲', '草图', '日光清亮', titles=TITLES)
        holdout, _ = self.pair('holdout', '乙', '插图', '空气清新', titles=TITLES)
        self.write_manifest(calibration, holdout, layout='eight')
        with self.assertRaisesRegex(ValueError, 'Unknown public document layout'):
            plan(self.manifest, self.root)
        holdout['envelope_bytes'] -= 1
        self.write_manifest(calibration, holdout, layout=AUTHORED_LAYOUT)
        with self.assertRaisesRegex(ValueError, 'complete authenticated envelope'):
            plan(self.manifest, self.root)

    def test_markers_invisible_selectors_and_mixed_identifier_are_measured_separately(self):
        for marker in ('\u2063\u2060\u2063', '\u2063\u2061\u2063', '[ZIS1', '[ZIM1', '[ZIM2'):
            self.assertEqual(surface_scores(marker + CARRIER, (CARRIER,))['exact_marker'], 1)
        for char in ('\u200d', '\ufe0f', '\U000e0100'):
            scores = surface_scores(CARRIER + char, (CARRIER,))
            self.assertEqual((scores['exact_marker'], scores['invisible_character']), (0, 1))
        for identifier in ('Urаl', 'A２'):
            self.assertEqual(surface_scores(identifier + '。', (CARRIER,))['confusable_identifier'], 1)
        self.assertEqual(surface_scores('中文 A［图］', (CARRIER,))['confusable_identifier'], 0)
        self.assertEqual(proportion(0, 1_000)['count'], 0)
        self.assertLess(proportion(0, 1_000)['wilson_95'][1], .01)


if __name__ == '__main__':
    unittest.main()
