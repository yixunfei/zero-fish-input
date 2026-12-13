"""Screen ordinary Mandarin wording suggestions before attempting any public carrier."""

from hashlib import sha256
import re

import context_question_reference as context
from interval_reference import MAX_CARRIER_UTF8


STYLE = (
    '你在帮读者改一条中文消息。开头直接用中文双引号写出你选的原词，再解释它为什么符合现状，'
    '以及另一种说法会让人怎样误解。两种说法都要用中文双引号逐字引用，不要引用其他词句。'
    '用一段自然的中文回答，约八十字，不加标题，不补充背景。'
)

# Each situation at position i makes the phrase at position i correct.
# The model sees the two options and one situation, without the expected answer label.
CASES = (
    ('展厅的近况', ('仍在布展', '正式开放'),
     ('画作还没挂完，观众暂时不能进馆。', '展览已经开幕，观众现在可以进馆参观。'),
     '展厅入口的告示该写{}还是{}？'),
    ('文件的去向', ('已经收到', '尚未收到'),
     ('对方发来的附件就在我的收件箱里，我已经打开看过了。', '我查遍了收件箱和垃圾邮件，还是没找到对方发来的附件。'),
     '回复对方时用{}还是{}更准确？'),
    ('问卷的要求', ('自愿填写', '必须填写'),
     ('这份问卷想填就填，不填也能参加体验。', '这份问卷是参加体验的必要条件，没填就不能参加。'),
     '问卷开头应该标明{}还是{}？'),
    ('等候的位置', ('楼内等候', '楼外等候'),
     ('同伴进了大楼才能看到我，我就在大厅里等他。', '我在大楼门前的露天广场等同伴，他不用进门。'),
     '想告诉他我在哪里，写{}还是{}合适？'),
    ('设备的检修', ('部分停用', '全部停用'),
     ('阅览室里有些电脑正在检修，其余的照常使用。', '阅览室里的电脑都在检修，没有能用的。'),
     '电脑的使用提示该写{}还是{}？'),
    ('行程的安排', ('暂未敲定', '已经确定'),
     ('出发日期还在商量，大家没拿定主意。', '大家商量好了出发日期，接下来就按这个日子走。'),
     '发消息说起出发日期，用{}还是{}？'),
    ('合唱团的招募', ('还有空位', '名额已满'),
     ('合唱团还缺人，新来的同学可以加入。', '合唱团已经招够了人，不能再接收新成员。'),
     '同学来问能不能加入，该答{}还是{}？'),
    ('借出的样书', ('请自行留存', '请交还样书'),
     ('这本样书看完可以带回家收藏，不用还给编辑部。', '这本样书只借给读者试读，看完要还给编辑部。'),
     '在随书的便条上写{}还是{}合适？'),
)
PREFIX = '周宁的改句练习，第 12 期，2026 年 4 月 9 日。'
LINK = '原稿 https://example.org/edit/12 。'


def openings(change_evidence, swap_order):
    """Build one visible eight-question document for a fixed pair of interventions."""
    result = []
    for index, (title, phrases, scenes, template) in enumerate(CASES):
        prefix = PREFIX if index == 0 else LINK if index == len(CASES) - 1 else ''
        first = (index % 2) ^ swap_order
        scene = scenes[(index // 2 % 2) ^ change_evidence]
        question = template.format(f'“{phrases[first]}”', f'“{phrases[1-first]}”')
        result.append(f'## {title}\n{prefix}{scene}{question}')
    return tuple(result)


def prompts():
    for evidence in (0, 1):
        for order in (0, 1):
            for index, prompt in enumerate(context.cues(openings(evidence, order)).values(), 1):
                yield (evidence, order, index), context.SYSTEM + STYLE + context.USER + prompt + context.ASSISTANT


def _measure(key, prompt, record):
    if (not isinstance(record, dict) or record.get('key') != list(key)
            or any(type(value) is not int for value in record['key'])
            or record.get('sha256') != sha256(prompt.encode()).hexdigest()
            or not isinstance(record.get('answer'), str) or len(record['answer'].encode()) > MAX_CARRIER_UTF8
            or record.get('stop') not in ('eos', 'limit')):
        raise ValueError('Invalid public wording probe result')
    evidence, order, number = key
    index = number - 1
    answer = record['answer']
    phrases = CASES[index][1]
    expected = (index // 2 % 2) ^ evidence
    first = (index % 2) ^ order
    quotes = re.findall('“([^“”]*)”', answer)
    remainder = re.sub('“[^“”]*”', '', answer)
    # The opening phrase is an observable signal, not a semantic judgment.
    lead = next((i for i, term in enumerate(phrases) if answer.startswith(f'“{term}”')), None)
    return dict(lead=lead, expected=expected, first=first, complete=record['stop'] == 'eos',
                present=all(term in answer for term in phrases),
                exact=set(quotes) == set(phrases) and not any(mark in remainder for mark in '“”‘’「」『』"'),
                single='\n' not in answer and '\r' not in answer)


def _literal(row):
    return row['complete'] and row['exact'] and row['single'] and row['lead'] == row['expected']


def assess(records):
    """Score all four interventions together. Never discard incomplete or contrary replies."""
    results = {}
    replies = {}
    for (key, prompt), record in zip(prompts(), records, strict=True):
        results[key] = _measure(key, prompt, record)
        replies.setdefault(key[:2], []).append(record['answer'])

    documents = []
    for (evidence, order), answers in replies.items():
        original = openings(evidence, order)
        text = '\n\n'.join(opening + '\n\n' + answer for opening, answer in zip(original, answers, strict=True))
        try:
            context.check_candidate(text, original, comparisons=tuple(case[1] for case in CASES))
            surface = True
        except ValueError:
            surface = False
        rows = [results[evidence, order, number] for number in range(1, len(CASES) + 1)]
        documents.append(dict(evidence=evidence, order=order, surface=surface,
                              all_literal=all(_literal(row) for row in rows)))

    rows = list(results.values())
    stable = []
    literal = []
    for number in range(1, len(CASES) + 1):
        variants = [value for key, value in results.items() if key[2] == number]
        if all(row['lead'] == row['expected'] for row in variants):
            stable.append(number)
        if all(_literal(row) for row in variants):
            literal.append(number)
    return dict(total=len(rows), completed=sum(r['complete'] for r in rows),
                correct_lead=sum(r['lead'] == r['expected'] for r in rows),
                opposite_lead=sum(r['lead'] == 1 - r['expected'] for r in rows),
                first_option=sum(r['lead'] == r['first'] for r in rows),
                unrecognized_lead=sum(r['lead'] is None for r in rows),
                both_present=sum(r['present'] for r in rows),
                exact_quotes=sum(r['exact'] for r in rows),
                literal=sum(map(_literal, rows)), stable_leads=stable, stable_literal=literal,
                documents=documents)
