package dev.zeroinput.ime.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HanShapeIndexTest {
    private val index = HanShapeIndex(
        listOf(
            "青\tqīng,jīng\t828\td\t龶月\t",
            "清\tqīng\t819\ta\t氵青\t龶月",
            "晴\tqíng\t61\ta\t日青\t龶月",
            "猜\tcāi\t233\ta\t犭青\t龶月",
            "蒨\tqiàn\t0\td\t艹倩\t青人",
            "海\thǎi\t437\ta\t氵每\t",
            "日\trì\t1840\tc\t\t",
            "綠\tlǜ\t390\ta\t糹彔\t",
        ).map { "$it\tpublic definition" }.joinToString("\n").reader().buffered(),
    )

    @Test fun directComponentsRankBeforeNestedMatchesAndDisplayTones() {
        val matches = index.similar("青", radical = false)
        assertEquals(listOf("清", "猜", "晴", "蒨"), matches.map { it.character })
        assertEquals("qīng", matches.first().pinyin)
        assertTrue(index.similar("日", radical = true).any { it.character == "晴" })
    }

    @Test fun knownCharacterPartsAndRadicalVariantsWorkAcrossForms() {
        assertTrue(index.similar("清", radical = false).any { it.character == "晴" })
        assertEquals(index.similar("氵", radical = true), index.similar("水", radical = true))
        assertTrue(index.similar("水", radical = true).any { it.character == "海" })
        assertTrue(index.similar("不存在", radical = false).isEmpty())
    }

    @Test fun bundledGrassAndLeatherRadicalsRecognizeTheirStructuralVariants() {
        val bundled = File("src/main/assets/shape/han-shapes.tsv").bufferedReader().use(::HanShapeIndex)
        fun matches(radical: String) = bundled.similar(radical, radical = true).map { it.character }.toSet()
        val grass = matches("艸")
        val direct = listOf("花", "茶", "草", "药", "蓝", "艺", "节")
        assertTrue(grass.containsAll(direct))
        assertTrue(matches("卄").containsAll(direct))
        assertTrue(grass.containsAll(listOf("猫", "描", "荒")))
        for (other in listOf("前", "立", "开", "弄", "甘", "升", "并", "共", "研")) {
            assertFalse(other in grass)
        }
        assertTrue("前" in matches("䒑"))
        for (radical in listOf("韋", "韦")) {
            assertTrue(matches(radical).containsAll(listOf("韩", "韓", "韧", "韌")))
        }
    }

    @Test fun pinyinSeedsIncludePolyphonesAndToneMarkedUmlaut() {
        assertEquals("public definition", index.seeds("jing").single().meaning)
        assertEquals("qīng · jīng", index.seeds("jing").single().pinyin)
        assertEquals("青", index.seeds("jing").single().character)
        assertEquals("綠", index.seeds("lv").single().character)
        assertTrue(index.seeds("qing").any { it.character == "青" })
        assertTrue(index.seeds("qing!").isEmpty())
    }
}
