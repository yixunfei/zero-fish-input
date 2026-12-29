package dev.zeroinput.engine.english

import com.sun.management.ThreadMXBean
import dev.zeroinput.engine.api.EngineKey
import java.lang.management.ManagementFactory
import kotlin.system.measureNanoTime
import org.junit.Test

/** Host-side comparison only. Timing is deliberately not a pass/fail threshold. */
class EnglishCostTest {
    @Test fun reportIndexAllocationsAndThreeKeyBursts() {
        val bean = ManagementFactory.getThreadMXBean() as? ThreadMXBean ?: return
        if (!bean.isThreadAllocatedMemorySupported || !bean.isThreadAllocatedMemoryEnabled) return
        val keys = referenceWords().filter { it.length >= 4 }.map { word ->
            word.take(3).map { EngineKey.Character(it.toString()) }
        }
        val seed = DefaultEnglishLexicon.words
        val samples = List(90) {
            val bytes = bean.currentThreadAllocatedBytes
            lateinit var engine: EnglishInputEngine
            val build = measureNanoTime { engine = EnglishInputEngine(seed) }
            val allocated = bean.currentThreadAllocatedBytes - bytes
            engine.start(publicEditor)
            val bursts = keys.map { group ->
                engine.reset()
                val elapsed = measureNanoTime { group.forEach { engine.handle(it) } }
                check(engine.snapshot.candidates.isNotEmpty())
                elapsed
            }
            engine.close()
            Triple(build, allocated, bursts)
        }.drop(40)
        val latency = samples.flatMap { it.third }.sorted()
        println("quality_cost words=${seed.size} prepare_ns=${samples.map { it.first }.sorted()[25]} " +
            "allocated_bytes=${samples.map { it.second }.sorted()[25]} burst_ns=${latency[latency.size / 2]} " +
            "p95_ns=${latency[latency.size * 95 / 100]}")
    }
}
