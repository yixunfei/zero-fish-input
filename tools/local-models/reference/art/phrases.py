"""Judge-only vocabulary check for the authored group C alternatives."""
import hashlib
import json
from pathlib import Path


# Original questions using common words checked against the reviewed Wanxiang base table.
# Each tuple preserves the same visible situation as its group B counterpart.
OPTIONS = (
    (
        ('收纳', '怎样安排收纳空间？'), ('分区', '怎样分区方便取放？'),
        ('采光', '如何改善采光？'), ('清洁', '怎样做好日常清洁？'),
        ('分类', '按用途分类方便吗？'), ('配色', '如何选择柔和的配色？'),
        ('装饰', '怎样精简装饰？'), ('整理', '如何养成整理习惯？'),
    ),
    (
        ('等候', '怎样安排等候区？'), ('通知', '通知怎样写更清楚？'),
        ('引导', '怎样引导人流？'), ('布置', '怎样灵活布置场地？'),
        ('保管', '随身物品如何保管？'), ('交谈', '怎样方便大家交谈？'),
        ('休息', '休息区怎样摆放座椅？'), ('分工', '清理场地怎样分工？'),
    ),
    (
        ('轮廓', '如何突出轮廓特点？'), ('质感', '怎样拍出表面质感？'),
        ('背景', '怎样选择背景颜色？'), ('角度', '拍摄角度如何影响外形？'),
        ('阴影', '怎样减轻阴影反差？'), ('色彩', '怎样搭配色彩更协调？'),
        ('细节', '画面如何取舍细节？'), ('存放', '怎样存放比较合适？'),
    ),
    (
        ('开场白', '开场白怎样写更亲切？'), ('标题', '标题如何排得醒目？'),
        ('配图', '怎样挑选合适的配图？'), ('问候', '怎样问候更亲切？'),
        ('路线', '怎样说明到达路线？'), ('陈列', '怎样安排墙面陈列？'),
        ('留言', '怎样让留言更方便？'), ('回顾', '怎样挑选活动回顾照片？'),
    ),
)


def check_table(table, expected):
    required = {word.encode() for group in OPTIONS for word, _ in group}
    if table.is_symlink() or not 0 < table.stat().st_size <= 64 * 1024 * 1024:
        raise ValueError('Expected the prepared public dictionary')
    digest = hashlib.sha256()
    total = 0
    with table.open('rb') as stream:
        while line := stream.readline(4097):
            total += len(line)
            if len(line) > 4096 or total > 64 * 1024 * 1024:
                raise ValueError('Unexpected public dictionary size')
            digest.update(line)
            word, tab, _ = line.partition(b'\t')
            if tab:
                required.discard(word)
    if required or digest.hexdigest() != expected:
        raise ValueError('Missing public terms or unexpected dictionary revision')


def verify():
    root = Path(__file__).resolve().parents[4]
    lock = json.loads((root / 'tools/dictionaries/sources.lock.json').read_bytes())
    name = 'dicts/jichu.dict.yaml'
    check_table(root / 'engine-rime/build/generated/publicDictionaryAssets/rime' / name,
                lock['preparedFiles'][name])
