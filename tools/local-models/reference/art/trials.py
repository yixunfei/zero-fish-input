"""Public Mandarin test inputs. Imported by the judge only after compiling both roles."""
import secrets

# Facts stay visible. The eight final questions are different within every document.
SCENES = (
    ('整理书桌', '我的书桌上放着常用的书和文具。', '书桌'),
    ('阳台种花', '阳台上的花盆摆得有些拥挤。', '花盆'),
    ('共享书架', '大家把常看的书放在共用书架上。', '书架'),
    ('读书会', '周五 14:20 集合，读书会改到 15:40 开始。', '会场'),
    ('周末市集', '周六 08:30 布置，10:00 开市。', '摊位'),
    ('夜间排练', '合唱排练从周二晚改到了周三晚。', '排练室'),
    ('木制笔盒', '浅色木制笔盒上有细密的纹理。', '笔盒'),
    ('帆布提包', '米色帆布包有宽肩带和小侧袋。', '提包'),
    ('陶瓷茶壶', '这把青色茶壶配着浅色的杯子。', '茶壶'),
    ('星河画廊', '星河画廊发布了展览通知，详情见 https://example.org/art。', '展厅'),
    ('青禾书屋', '青禾书屋的开放日安排见 https://example.org/books。', '书屋'),
    ('春风花店', '春风花店的插花活动已经开放报名。', '花店'),
)
QUESTIONS = (
    ('构图', '我想把{}画在画面中间。', '怎样安排周围的留白，才能让主体更突出？'),
    ('轮廓', '我正在用铅笔勾画{}的外形。', '怎样控制线条的轻重，让轮廓更自然？'),
    ('光线', '窗外的光落在{}上。', '怎样描绘明暗交界处，让光线显得柔和？'),
    ('色彩', '我想用水彩表现{}的颜色。', '冷色和暖色应该怎样搭配，才能让画面协调？'),
    ('背景', '我在画{}时发现背景很杂乱。', '怎样简化背景，又能保留周围的环境特点？'),
    ('细节', '画面里的{}有很多小细节。', '应该如何取舍细节，避免画面显得零碎？'),
    ('空间', '我想在速写本上画出{}的立体感。', '怎样处理近处和远处的线条，才能拉开距离？'),
    ('收尾', '我已经画好了{}的大致形状。', '最后怎样检查画面的整体效果，避免修改过度？'),
)


# Group B changes only the visible, authored questions. No group ID enters the model or reader.
BRIEF = (
    (
        ('位置', '{}周围很挤。', '怎样腾出空间？'),
        ('取放', '{}旁常要拿东西。', '怎样摆放更顺手？'),
        ('采光', '{}靠窗。', '怎样利用自然光？'),
        ('清洁', '{}容易积灰。', '日常如何打理？'),
        ('分类', '{}旁有些杂物。', '如何分类收纳？'),
        ('配色', '{}放在浅色背景前。', '怎样搭配颜色？'),
        ('装饰', '想装点{}。', '如何避免显得杂乱？'),
        ('维护', '{}刚整理好。', '怎样保持整洁？'),
    ),
    (
        ('到达', '有人先到{}。', '怎样安排等候？'),
        ('提示', '{}有新安排。', '怎样提醒大家？'),
        ('引导', '{}周围人多。', '怎样指引方向？'),
        ('布置', '{}空间有限。', '如何布置更灵活？'),
        ('物品', '{}有些杂物。', '怎样收好随身物品？'),
        ('交流', '{}有点吵。', '怎样听清交流内容？'),
        ('休息', '{}附近有空地。', '怎样布置休息区？'),
        ('收尾', '{}要恢复原样。', '怎样分工整理？'),
    ),
    (
        ('外形', '想介绍{}。', '如何描述轮廓？'),
        ('材质', '想拍{}的表面。', '怎样表现质感？'),
        ('背景', '要拍摄{}。', '背景怎么选？'),
        ('角度', '{}放在桌上。', '怎样选拍摄角度？'),
        ('光影', '{}背光。', '怎样柔化阴影？'),
        ('颜色', '{}旁有彩纸。', '如何搭配色彩？'),
        ('细节', '想画{}。', '哪些细节值得保留？'),
        ('收藏', '{}暂时不用。', '如何妥善收纳？'),
    ),
    (
        ('介绍', '想介绍{}。', '怎样写开场白？'),
        ('海报', '{}需要海报。', '标题怎么排版？'),
        ('配图', '想给{}配图。', '怎样选择照片？'),
        ('问候', '{}迎来新客。', '怎样打招呼更自然？'),
        ('路线', '{}入口不显眼。', '怎样指路更清楚？'),
        ('陈列', '{}有空白墙面。', '怎样布置展示区？'),
        ('留言', '{}想收集意见。', '怎样设计留言板？'),
        ('回顾', '想记录{}的活动。', '如何整理照片？'),
    ),
)


def openings(index, number, group='drawing'):
    if not 0 <= index < len(SCENES) or not 1000 <= number <= 9999:
        raise ValueError('Invalid public scene')
    title, fact, subject = SCENES[index]
    if group == 'drawing':
        questions = QUESTIONS
    elif group == 'brief':
        questions = BRIEF[index // 3]
    elif group == 'phrases':
        from reference.art.phrases import OPTIONS
        questions = [(heading, scene, question)
                     for (heading, scene, _), (_, question) in zip(BRIEF[index // 3], OPTIONS[index // 3], strict=True)]
    else:
        raise ValueError('Invalid public question group')
    return '\n\n'.join(f'## {title}的{heading}\n第{number}期。{fact if i == 0 else ""}'
                           + scene.format(subject) + question
                           for i, (heading, scene, question) in enumerate(questions))


def trial(index, size, group='drawing'):
    source = openings(index, secrets.randbelow(9000) + 1000, group)
    return secrets.token_bytes(16), secrets.token_bytes(size), source.encode()
