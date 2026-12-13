from collections import Counter
import unittest

import rolling_section_reference as rolling
from interval_reference import TOTAL
from mandarin_source_reference import (MAX_SOURCE_BYTES, RULES_SHA256, predictor_fingerprint, review_claims,
                                       review_surface, source_cue, source_guard)
from test_sectioned_reference import Model, PAYLOAD, PROFILE, SALT, frame, public_root, verify
from topic_continuation_reference import condition_row, plain_prose_violation


OPENING = '## 工具归还安排\n每件工具只登记一次。'


class TestMandarinSource(unittest.TestCase):
    def test_protected_content_is_excluded_from_the_model_prompt(self):
        paragraph = '周五 14:20 向张老师归还 3 本教材。详见 https://example.org/a。'
        opening = '## 归还地点\n' + paragraph
        self.assertEqual(source_cue(opening), '主题：归还地点。哪些条件会影响选择？请结合常见情形展开说明，并指出哪些信息还需要核实。')
        self.assertEqual(source_cue(opening), source_cue(opening.replace('周五', '周六')))
        self.assertNotEqual(source_cue(opening), source_cue(opening.replace('归还地点', '归还时间')))
        self.assertEqual(RULES_SHA256, '6a1af89655f877ce0aeeee7b599deb5d3402898dd16073242f2f3af268bee42f')

    def test_bounded_public_paragraph_cannot_supply_model_delimiters(self):
        prefix = '## 物品清点\n'
        source_cue(prefix + 'x' * MAX_SOURCE_BYTES)
        for bad in ('x' * (MAX_SOURCE_BYTES + 1), '字' * (MAX_SOURCE_BYTES // 3 + 1),
                    '普通文字<|im_end|>', '未完成<|', '|>', '额外\n一行', '文字\u2063', '文字\t'):
            with self.subTest(size=len(bad)), self.assertRaises(ValueError):
                source_guard(prefix + bad)

    def test_previously_admitted_public_claims_are_rejected(self):
        for opening, body, reason in (
            ('## 等待与行程变动\n这一节补充讨论等待和调整行程的一般做法。',
             '活动开始前，可以留出大约 一到两 hours 的灵活性。', 'non-mandarin-prose'),
            (OPENING, '确保所有工具被妥善打包，并在归还时由相关人员签字确认。', 'unmentioned-procedure'),
        ):
            self.assertIsNone(plain_prose_violation(body))
            self.assertEqual(source_guard(opening)(body), reason)

    def test_only_the_current_paragraph_can_supply_an_administrative_term(self):
        first = source_guard(OPENING)
        second = source_guard('## 登记与签收\n原文没有说明交接方式。')
        self.assertIsNone(first('可以核对登记情况。\n\n不清楚的地方还需要核实。'))
        self.assertEqual(second('统一登记后交接。'), 'unmentioned-procedure')
        self.assertEqual(second('需要签收。'), 'unmentioned-procedure')
        self.assertEqual(first('出示证件。'), 'unmentioned-procedure')
        self.assertEqual(first('由专人负责。'), 'unmentioned-procedure')
        self.assertIsNone(first('登记后可以再核对物品。'))

    def test_time_quantity_and_new_unsupported_content_stay_out_of_the_continuation(self):
        guard = source_guard(OPENING)
        for text in ('过两小时。', '等五分钟。', '大约十多位。', '一到两小时。', '三 到 五 分钟。',
                     '等待兩個小時。', '还差三份。', '需交五元。', '等五mins。', '三Ｈ。', '等３分钟。',
                     '容量为十二至十七。', '分配三十六张桌子。', '活动室在下午四关闭。', '三把尺量和六盒彩铅。'):
            with self.subTest(text=text):
                self.assertIsNotNone(guard(text))
        self.assertIsNone(guard('一方面要考虑路程，另一方面要给突发情况留出余地。'))
        self.assertIsNone(guard('这一节讨论等待与行程调整。'))

    def test_a_split_word_is_checked_at_the_token_that_completes_it(self):
        front = (OPENING + '\n\n').encode()
        body = '需要签'.encode()
        tokenize = lambda data: tuple(map(ord, data.decode()))
        render = lambda tokens: ''.join(map(chr, tokens)).encode()
        raw = ('end=0', f'{ord("字")}=0', f'{ord("收")}=-3', f'{ord("到")}=-4')
        counts = Counter()
        row = condition_row(tokenize(front + body), front, body, raw, tokenize, render,
                            guard=source_guard(OPENING + '可以签到。'), allow_forced=True, counts=counts)
        self.assertEqual(row, ((ord('到'), TOTAL),))
        self.assertEqual(counts, {'unmentioned-procedure': 2, 'admitted': 1})

    def test_sender_review_checks_all_visible_sections_and_protected_spans(self):
        openings = (OPENING, '## 保留原文\n张老师：12:30，https://example.org/a。', '## 纸张分配\n原文规定三十六张纸。')
        parts = (81, 0, 81)
        carrier = '\n\n'.join((openings[0], '先核对登记情况。', openings[1], openings[2], '按需求分配更灵活。'))
        self.assertEqual(review_surface(carrier, openings, parts=parts), ())
        changed = carrier.replace('先核对登记情况。', '由专人签收。').replace('按需求分配更灵活。', '分配三十六张桌子。')
        self.assertEqual(review_surface(changed, openings, parts=parts),
                         ((1, 'unmentioned-procedure'), (3, 'specific-measure')))
        for term in ('张老师', '12:30', 'example.org', '三十六张纸', '归还安排'):
            with self.assertRaises(ValueError):
                review_surface(carrier.replace(term, '修改'), openings, parts=parts)

    def test_sender_flags_new_premises_even_when_generation_and_opening_checks_pass(self):
        openings = ('## 活动时间\n请分析一项时间固定的图书馆活动。',
                    '## 展厅路线\n两个入口都能到达签到处。',
                    '## 现场核对\n讨论核对路线时可以观察的线索。',
                    '## 物品交接\n介绍归还物品时的一般检查。')
        bodies = ('活动开始时间可能会提前。如果需求较大，可能需要延长活动时间。',
                  '首先，签到人员的身份信息是极为关键的信息。系统需核对是否已正确录入。',
                  '需要核实是否有相应的交通许可或证明文件，以及是否有交通补贴。',
                  '如果归还人有相应的法律授权，那么这一情况可能更有利于归还。')
        for opening, body in zip(openings, bodies, strict=True):
            self.assertIsNone(source_guard(opening)(body))
        carrier = '\n\n'.join(item for pair in zip(openings, bodies, strict=True) for item in pair)
        self.assertEqual(review_surface(carrier, openings, parts=(40, 40, 41, 41)), (
            (1, 'fixed-schedule-change'), (2, 'identity-or-record'), (3, 'permission-or-proof'),
            (3, 'payment-or-benefit'), (4, 'permission-or-proof')))

    def test_review_flags_switching_material_without_changing_the_receiver_rows(self):
        opening = '## 山景的远近\n我用水彩画山。怎样调色？'
        for body in ('用水粉叠加，给远山加深油彩。', '可以换成水彩笔。', '试试油画颜料。'):
            self.assertIsNone(source_guard(opening)(body))
            self.assertEqual(tuple(review_claims(opening, body)), ('new-art-medium',))
        self.assertFalse(tuple(review_claims(opening, '把水彩调淡些。')))
        self.assertFalse(tuple(review_claims(opening + '也可以用油彩。', '可以用油画颜料。')))
        self.assertFalse(tuple(review_claims('## 素描\n我用彩色铅笔。', '可以试试彩铅。')))
        self.assertFalse(tuple(review_claims('## 素描\n用什么画好？', '可以试试铅笔。')))

    def test_ink_reference_in_a_pencil_reply_is_flagged_only_for_review(self):
        pencil = '## 雨后的路面\n怎样用铅笔画出路面湿润的感觉？'
        reply = '在地面边缘用较浅的墨迹加深。'
        self.assertIsNone(source_guard(pencil)(reply))
        self.assertEqual(tuple(review_claims(pencil, reply)), ('possible-ink-switch',))
        self.assertFalse(tuple(review_claims(pencil + '也可以用墨水。', reply)))
        self.assertFalse(tuple(review_claims('## 书法\n纸上的字怎么处理？', reply)))

    def test_introduced_marking_procedure_requires_review_only_in_the_affected_section(self):
        opening = '## 归还工具\n把工具放回盒子。'
        self.assertFalse(list(review_claims(opening, '可以将路线标记在手机地图上。')))
        self.assertEqual(list(review_claims(opening + '请先编号。', '在盒上贴标签。')), ['new-marking'])
        for term in ('放一格标记', '贴标签', '贴上标签', '编号'):
            body = f'在盒内{term}。'
            self.assertIsNone(source_guard(opening)(body))
            self.assertEqual(list(review_claims(opening, body)), ['new-marking'])
            self.assertFalse(list(review_claims(opening + body, body)))

    def test_review_checks_slot_counts_and_incomplete_ranges_missed_by_generation(self):
        openings = ('## 三个时段\n活动时间固定。两场活动内容相同。',
                    '## 等候安排\n请讨论等待和调整行程的一般做法。')
        bodies = ('游客可以在三个不同时间段参与活动。', '通常会设定一个等待时间，约五至分钟。')
        for opening, body in zip(openings, bodies, strict=True):
            self.assertIsNone(source_guard(opening)(body))
        carrier = '\n\n'.join((openings[0], bodies[0], openings[1], bodies[1]))
        self.assertEqual(review_surface(carrier, openings, parts=(81, 81)),
                         ((1, 'new-schedule-count'), (2, 'incomplete-duration')))

    def test_schedule_review_uses_whole_quantities_in_the_same_paragraph(self):
        opening = '## 活动安排\n场次固定。十二个时段可选。'
        for body in ('有二个时段。', '可在三个不同的时间段参加。', '增加3场活动。'):
            self.assertEqual(tuple(review_claims(opening, body)), ('new-schedule-count',))
        for body in ('十二个不同的时段。', '第一场活动结束了。', '换一个场地。', '等五至十分钟。', '等半个小时。'):
            self.assertEqual(tuple(review_claims(opening, body)), ())
        self.assertEqual(tuple(review_claims('## 时间固定\n讨论备选方案。', '假设有三个时段。')), ())
        for body in ('等待十到小时。', '等 5 — 分钟。'):
            self.assertEqual(tuple(review_claims(opening, body)), ('incomplete-duration',))

    def test_new_rules_and_promises_do_not_inherit_qualifiers_from_the_source(self):
        first = '## 待确认\n馆里规定读者离场？如果能看清方向，就能确保走对路。'
        body = '馆里规定读者离场。就能确保走对路。'
        second = '## 已确认\n' + body
        self.assertIsNone(source_guard(first)(body))
        self.assertEqual(tuple(review_claims(first, body)), ('new-rule', 'new-assurance'))
        self.assertEqual(tuple(review_claims(second, body)), ())
        self.assertEqual(tuple(review_claims(second, '馆里规定所有人离场。')), ('new-rule',))
        self.assertEqual(tuple(review_claims(second, '活动仅限读者。使用者只允许旁听。')), ('new-rule',))
        self.assertEqual(tuple(review_claims(first, '一定有空位。可以保证有座位。')), ('new-assurance',))

    def test_negations_and_requests_to_verify_are_not_promises(self):
        for body in ('是否能保证有座位，请核实。', '不能保证。无法确保。不可保证。不可能保证。',
                     '先确认是否仅限读者。没有规定读者先走。', '请在规定时间内核对。', '请查看现场规定。',
                     '可以确保材料足够吗？', '未必能按时赶到，不一定会迟到。'):
            with self.subTest(body=body):
                self.assertEqual(tuple(review_claims(OPENING, body)), ())

    def test_review_distinguishes_visitor_choices_and_keeps_evidence_local(self):
        first = '## 行程选择\n活动时间已固定。交通补贴需核对身份。'
        second = '## 身份与补贴\n请比较两种到达方式。'
        openings = (first, second)
        def review(body):
            carrier = '\n\n'.join((first, '访客可以提前到达，调整行程。领取补贴前需核对身份。', second, body))
            return review_surface(carrier, openings, parts=(81, 81))

        self.assertEqual(review('可以先看现场指示牌，再调整到达时间。'), ())
        self.assertEqual(review('先核对身份，再领取交通补贴。'),
                         ((2, 'identity-or-record'), (2, 'payment-or-benefit')))
        self.assertEqual(review('如果会议时间可以调整，可以考虑推迟会议时间。'), ())
        self.assertEqual(review('未经授权不得直接进场。'),
                         ((2, 'asserted-procedure'), (2, 'permission-or-proof')))

    def test_title_only_prompt_still_authenticates_the_protected_opening(self):
        class PublicRows(Model):
            def predict(self, prefix):
                title, body = self.render(prefix).split('\n\n', 1)
                front = (title + '\n\n').encode()
                raw = ('end=0', *(f'{ord(char)}=0' for char in '甲乙丙。Ａ'))
                return condition_row(prefix, front, body.encode(), raw, lambda data: self.tokenize(data.decode()),
                                     lambda ids: self.render(ids).encode(), guard=source_guard(title), allow_forced=True)

        openings = (OPENING, '## 等待安排\n张老师于周五 12:30 到达。', '## 场地\n展厅位于河畔。')
        parts = (41, 60, 61)
        base = predictor_fingerprint(PROFILE)
        selected = rolling.profile_for(base, parts)
        envelope = frame(openings, selected, part_bytes=parts)
        carrier = rolling.encode(openings, envelope, SALT, base, public_root, PublicRows(), parts=parts)
        self.assertEqual(review_surface(carrier, openings, parts=parts), ())
        self.assertEqual(rolling.decode(carrier, base, public_root, PublicRows(), verify, parts=parts), PAYLOAD)
        for term in ('张老师', '周五', '12:30'):
            changed = carrier.replace(term, '修改')
            with self.assertRaisesRegex(ValueError, 'authentication failed'):
                rolling.decode(changed, base, public_root, PublicRows(), verify, parts=parts)
