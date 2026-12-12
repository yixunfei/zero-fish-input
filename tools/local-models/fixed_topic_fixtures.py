"""Public calibration text for the early fixed-topic profiles only."""

from hashlib import sha256

TOPICS = {
    '## 河畔图书馆活动时间': (
        '比较公开活动的可选时段。依次谈到出门和抵达的弹性、等待成本、临时变动的应对，'
        '以及按个人需要选择时段的方法。讨论一般原则。'),
    '## 工作室物料分发': (
        '比较公平分配工作室物料的方法。谈均分与按需求分配各有什么得失，'
        '如何利用可共用和会用完的不同物料，以及实际分配之前怎样确认需求。'),
    '## 展厅签到路线': (
        '比较参观场所的步行路线。谈路线指示、通行方便程度和对场地的熟悉程度，'
        '也谈如何根据现场能看到的信息判断路程和改选路线。'),
    '## 工具归还安排': (
        '比较集中归还和随用随还的工具管理方式。谈工具交接、核对状态、'
        '物品不齐时的处理，以及使用区和归还处之间的协调。'),
}
COMPANION_TOPICS = (
    ('## 等待与行程变动\n这一节补充讨论等待和调整行程的一般做法。',
     '就参加公共活动写一段完整的讨论。谈出发前怎样预留调整余地，'
     '到场后怎样判断继续等待是否合适，以及事后怎样改进下一次的安排。'),
    ('## 共用物料的周转\n这一节补充讨论短缺和借用的一般处理方法。',
     '写一段关于手工工作室的物料周转说明。谈如何识别常用与偶尔使用的工具，'
     '物料不够时如何保留替代方案，以及如何观察新的分配方法是否有效。'),
    ('## 路线的现场核对\n这一节补充讨论核对路线时可以观察的线索。',
     '写一段关于在陌生的展示场所寻找路线的说明。谈先确定方向再看标识的好处，'
     '如何辨认走错的迹象，以及怎样把现场观察与已经知道的路线结合起来。'),
    ('## 归还时的状态核对\n这一节补充讨论物品交接的一般检查。',
     '写一段关于共用物品如何保持可用状态的说明。谈归还时怎样分辨物品是否完整，'
     '怎样确认交接，以及怎样避免影响后来的使用者。'),
)


def profile_hashes(candidate_limit, continuation_limit, style, specific, parts):
    topic = sha256(
        b'ZeroInput fact-isolated public topics v1\0'
        + candidate_limit.to_bytes(2, 'big') + continuation_limit.to_bytes(2, 'big')
        + '\0'.join((style, *specific, *(value for pair in TOPICS.items() for value in pair))).encode('utf-8')
    ).hexdigest()
    paired = sha256(
        b'ZeroInput paired public topics v1\0' + bytes.fromhex(topic) + bytes(parts)
        + '\0'.join(value for pair in COMPANION_TOPICS for value in pair).encode('utf-8')
    ).hexdigest()
    return topic, paired
