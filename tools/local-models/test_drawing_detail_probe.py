from copy import deepcopy
from hashlib import sha256
import unittest

import drawing_detail_probe as detail
import drawing_study_reference as study
from test_locked_answer_reference import PublicRows


class DrawingDetailTest(unittest.TestCase):
    def test_prompt_controls_have_identical_fixed_openings_and_questions(self):
        prompts = dict(detail.prompts())
        self.assertEqual(len(set(prompts.values())), 40)
        self.assertEqual(sha256(''.join(prompts.values()).encode()).hexdigest(),
                         'f9db1ffd0ed425b18484d0945e2da823368d9b1611e560bc52a4985ff62f86ca')
        sources = ''.join(t for mode in detail.MODES for t in detail.openings(mode))
        self.assertEqual(sha256(sources.encode()).hexdigest(),
                         '1055d51adc8ab0d21388be2f4f84f31ed367259ff74526919019521cccc217b6')
        fixed = detail.openings('fixed')
        self.assertEqual(fixed, detail.openings('focused'))
        self.assertEqual(fixed, detail.openings('question'))
        self.assertEqual(fixed, detail.openings('material'))
        for i, opening in enumerate(fixed, 1):
            scene = detail.context.situation(opening)
            question = detail.context.focused.question(opening)
            self.assertIn(scene + question, prompts['fixed', i])
            self.assertEqual(prompts['focused', i].replace(scene, ''), prompts['question', i])
            self.assertNotIn(scene, prompts['question', i])
            self.assertIn(question, prompts['question', i])
            tool = detail.EXERCISES[i - 1][1]
            self.assertEqual(prompts['material', i], prompts['question', i].replace(
                question, f'我用{tool}作画。' + question))
            self.assertNotIn('光从', prompts['material', i])
        self.assertNotIn('周宁', ''.join(prompts.values()))
        self.assertNotIn('example.org', ''.join(prompts.values()))

    def test_malformed_last_setup_rejected_before_sealing_or_inference(self):
        originals = detail.openings('fixed')
        for term, replacement in (('高光偏右下', '高光偏右上'), ('投影偏左上', '投影偏右下'),
                                  ('光从右下方照过来', '光从左上方照过来'), ('水壶的高光', '窗框的高光'),
                                  ('高光偏右下', '高光偏中间')):
            last = originals[-1].replace(term, replacement)
            self.assertNotEqual(last, originals[-1])
            with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                study.encode((*originals[:-1], last), PublicRows(), bytes(16), self.fail, self.fail)

    def test_explicit_positions_and_tools_stay_with_the_author(self):
        fixed = detail.openings('fixed')
        for i, reply in ((0, '左上方投影偏右，右下方有透明感。'), (0, '把高光移到荷叶。'),
                         (2, '使用厚涂的材料并添加天然材质的纹理。'), (2, '用干刷技法表现粗糙纹理。'),
                         (3, '用圆珠笔勾勒出石子的弧度。'),
                         (4, '需选择明暗对比强烈的光线。'), (5, '光从左边照过来。')):
            with self.subTest(reply=reply), self.assertRaises(ValueError):
                study._check_reply(i, fixed[i], reply, None)
        study._check_reply(2, fixed[2], '用铅笔画些细碎的短线，和木桌上平滑的长线作对比。', None)
        self.assertFalse(study.pencil_review('## 笔触\n我用水彩画水珠。怎样画出通透感？', '试试厚涂。'))
        self.assertFalse(study.pencil_review('## 线条\n我用铅笔和圆珠笔画树。怎样勾线？', '用圆珠笔勾线。'))

    def test_highlight_can_be_discussed_without_moving_it(self):
        for case, opening in zip(detail.EXERCISES, detail.openings('fixed'), strict=True):
            _, _, _, subject, light, _ = case
            shadow = study.OPPOSITE[light]
            self.assertEqual(study.fixed_light(opening), (subject, light, shadow))
            for safe in ('高光处略淡，阴影处略深。', '在高光处留白。', f'{subject}的高光偏{light}，投影在{shadow}方。'):
                self.assertFalse(study.placement_review(opening, safe))
            for wrong in (f'高光偏{shadow}。', f'{light}方的投影。', f'高光不在{light}。',
                          f'画框的高光偏{light}。', '高光应该在画框上。', '调整光源。'):
                self.assertTrue(study.placement_review(opening, wrong))

    def test_empty_truncated_or_misaligned_results_cannot_pass(self):
        records = [dict(key=list(key), sha256=sha256(prompt.encode()).hexdigest(), stop='eos',
                        answer=detail.EXERCISES[key[1] - 1][3] + '需要细看。')
                   for key, prompt in detail.prompts()]
        records[0]['answer'] = ''
        records[-1]['stop'] = 'limit'
        scores = detail.assess(records)
        self.assertFalse(scores['open']['rows'][0]['complete'])
        self.assertNotIn(8, scores['material']['subject_without_setup'])
        self.assertFalse(scores['material']['surface'])
        for field, value in (('key', ['open', True]), ('sha256', 'x'), ('answer', 4), ('stop', 'unknown')):
            changed = deepcopy(records)
            changed[0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                detail.assess(changed)
        for wrong in (records[:-1], records[::-1], records + [records[0]]):
            with self.assertRaises(ValueError):
                detail.assess(wrong)
