package dev.zeroinput.engine.english

import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.InputEngine
import java.util.Locale
import org.junit.Test

class EnglishMessageTest {
    private data class Score(val ok: Boolean, val actions: Int, val length: Int)

    // One tap per letter, Shift, separator or selection. Select only if the trailing space is wanted.
    private fun replay(engine: InputEngine, target: String): Score {
        engine.reset()
        val output = StringBuilder()
        var taps = 0
        var cursor = 0
        while (cursor < target.length) {
            val letter = target[cursor++]
            if (letter.isUpperCase()) taps++
            val key = if (letter == ' ') EngineKey.Space else EngineKey.Character(letter.toString())
            val update = engine.handle(key)
            taps++
            if (!update.consumed) return Score(false, taps, target.length)
            output.append(update.committedText)
            val raw = update.snapshot.rawInput
            if (raw.length < 3) continue
            val index = update.snapshot.candidates.indexOfFirst {
                it.text.length > raw.length && target.startsWith(it.text + " ", cursor - raw.length)
            }
            if (index > 0) {
                output.append(engine.selectCandidate(index).committedText)
                taps++
                cursor += update.snapshot.candidates[index].text.length + 1 - raw.length
            }
        }
        if (engine.snapshot.isComposing) {
            output.append(engine.handle(EngineKey.Enter).committedText)
            taps++
        }
        return Score(output.toString() == target, taps, target.length)
    }

    @Test fun fewerActionsForTheSameCompleteMessages() {
        val data = checkNotNull(javaClass.getResource("/english-messages.tsv")).readText().replace("\r\n", "\n")
        check(sha256(data) == "f920128269c20f4a3346baf1e239d613533f1c3a9b6b6113c8e0b691d2431371")
        val messages = data.trimEnd().lines()
        check(messages.distinct().size == 100)
        EnglishInputEngine(referenceWords()).use { old ->
            old.start(publicEditor)
            preparedEnglish().use { current ->
                val groups = messages.groupBy({ it.substringBefore('\t') }, { it.substringAfter('\t') })
                for ((group, tasks) in groups + ("all" to groups.values.flatten())) {
                    val scores = tasks.map { replay(old, it) to replay(current, it) }
                    val pairs = scores.filter { it.first.ok && it.second.ok }
                    val length = pairs.sumOf { it.first.length }
                    val before = pairs.sumOf { it.first.actions }
                    val after = pairs.sumOf { it.second.actions }
                    val completed = scores.count { it.first.ok } to scores.count { it.second.ok }
                    println("quality_messages $group n=${tasks.size} completed=$completed chars=$length " +
                        "taps=$before->$after rate=" + String.format(Locale.ROOT, "%.2f->%.2f",
                        100.0 * before / length, 100.0 * after / length))
                    check(pairs.size == tasks.size && after <= before)
                    if (group == "all") check(after < before)
                }
            }
        }
    }
}
