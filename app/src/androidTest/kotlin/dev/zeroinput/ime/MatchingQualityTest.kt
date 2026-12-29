package dev.zeroinput.ime

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.zeroinput.engine.api.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MatchingQualityTest {
    @Test fun publicSpellingFixturesReportRankingAndFalsePositiveChanges() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val graph = (instrumentation.targetContext.applicationContext as ZeroInputApplication).graph
        val clean = listOf("nihao" to "你好", "zhongguo" to "中国", "shijie" to "世界", "gongzuo" to "工作",
            "xuexi" to "学习", "mingtian" to "明天", "jintian" to "今天", "xiexie" to "谢谢",
            "zaijian" to "再见", "pengyou" to "朋友", "shouji" to "手机", "jisuanji" to "计算机",
            "tianqi" to "天气", "shurufa" to "输入法", "kuaile" to "快乐", "beijing" to "北京")
        val typo = listOf("nihso" to "你好", "nihoa" to "你好", "nihaao" to "你好", "zhongguoo" to "中国",
            "shijiee" to "世界", "gongzuoo" to "工作", "mingtiam" to "明天", "penhyou" to "朋友")
        val all = clean + typo
        check(clean.size == 16 && typo.size == 8 && all.map { it.first }.distinct().size == 24)
        val results = (0..1).map { enabled ->
            graph.engineExecutor.submit<List<Int>> {
                check(graph.rime.warmUp())
                checkNotNull(graph.rime.createNativeOrNull(ChineseInputOptions(experimentalTypoCorrection = enabled == 1))).use { engine ->
                    engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                    all.map { (input, expected) ->
                        engine.reset()
                        input.forEach { engine.handle(EngineKey.Character(it.toString())) }
                        check(engine.snapshot.candidates.isNotEmpty())
                        engine.snapshot.candidates.take(5).indexOfFirst { it.text == expected }
                    }
                }
            }.get(60, TimeUnit.SECONDS)
        }
        instrumentation.sendStatus(0, Bundle().apply {
            putString("quality_clean_fixtures", clean.size.toString())
            putString("quality_typo_fixtures", typo.size.toString())
            for ((index, values) in results.withIndex()) {
                for ((label, subset) in listOf("clean" to values.take(clean.size), "typo" to values.drop(clean.size))) {
                    putString("quality_${index}_${label}_top1", subset.count { it == 0 }.toString())
                    putString("quality_${index}_${label}_top5", subset.count { it >= 0 }.toString())
                }
            }
            for (limit in listOf(1, 5)) {
                val before = results[0].map { it in 0 until limit }
                val after = results[1].map { it in 0 until limit }
                putInt("quality_typo_fixed_top$limit", (clean.size until all.size).count { !before[it] && after[it] })
                putInt("quality_regressed_top$limit", all.indices.count { before[it] && !after[it] })
            }
        })
        verifyRanks(results)
    }

    private fun verifyRanks(runs: List<List<Int>>) {
        check(runs.size == 2)
        runs.forEachIndexed { mode, ranks ->
            check(ranks.size == 24 && ranks.all { it in -1..4 })
            // Every one of the 16 original clean fixtures must remain first in both configurations.
            ranks.take(16).forEachIndexed { id, rank -> check(rank == 0) { "Clean fixture $id fell in mode $mode" } }
            val typo = ranks.drop(16)
            check(typo.count { it >= 0 } >= if (mode == 0) 4 else 8)
            if (mode == 1) check(typo.count { it == 0 } >= 5)
        }
    }

    @Test fun missingOrDegradedPublicRanksFailTheGate() {
        val full = List(24) { 0 }
        verifyRanks(listOf(full, full))
        for (bad in listOf(emptyList(), full.dropLast(1), listOf(1) + full.drop(1), full.take(16) + List(8) { -1 })) {
            check(runCatching { verifyRanks(listOf(full, bad)) }.exceptionOrNull() is IllegalStateException)
        }
        check(runCatching { verifyRanks(listOf(full)) }.isFailure)
    }
}
