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


def trial(index, size):
    title, fact, subject = SCENES[index]
    number = secrets.randbelow(9000) + 1000
    source = '\n\n'.join(f'## {title}的{heading}\n第{number}期。{fact if i == 0 else ""}'
                           + scene.format(subject) + question
                           for i, (heading, scene, question) in enumerate(QUESTIONS))
    return secrets.token_bytes(16), secrets.token_bytes(size), source.encode()
