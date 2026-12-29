package dev.zeroinput.engine.english

import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.InputEngine
import dev.zeroinput.engine.api.InputLanguage
import org.junit.Test
import java.io.File
import java.security.MessageDigest

internal val publicEditor = EditorContext(InputLanguage.ENGLISH, false, false, null, predictionsAllowed = true)

internal fun sha256(text: String): String = MessageDigest.getInstance("SHA-256")
    .digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

internal fun referenceWords() = DefaultEnglishLexicon.words.take(691).also {
    check(sha256(it.joinToString("\n")) == "0f294417f785b1fa15e71ed003ae937ae4d5aa6f258f543d4d9e3bafc67157a7")
}

internal fun preparedEnglish(): InputEngine = EnglishEngineFactory().run {
    prepare()
    createImmediate().also { it.start(publicEditor) }
}

class EnglishQualityTest {
    private fun targets(): List<String> {
        val source = File("../engine-dictionary/src/main/resources/word-associations.tsv").readText()
        check(sha256(source) == "778d14920b9a4f505c42cb29f8394778ea459ad1125562c04107349821da8d23")
        val rows = source.lineSequence().filter { it.startsWith("en\t") }.toList()
        check(rows.size == 758)
        val valid = Regex("[a-z']{4,}")
        val words = rows.map { it.split('\t')[2].trim().lowercase() }.filter(valid::matches).distinct().sorted()
        check(words.size == 224)
        check(sha256(words.joinToString("\n")) == "7ea0a6afda2e8a734af59cd13c15fd9b9d94322f5574b4fc261e77c553d2e904")
        return words
    }

    private fun hits(engine: InputEngine, words: List<String>): Set<Int> = words.indices.filterTo(mutableSetOf()) { i ->
        engine.reset()
        val prefix = words[i].take(3)
        prefix.forEach { check(engine.handle(EngineKey.Character(it.toString())).consumed) }
        val page = engine.snapshot.candidates
        check(page.size in 1..8 && page.first().text == prefix) { "Literal missing at fixture $i" }
        page.drop(1).any { it.text == words[i] }
    }

    @Test fun longPrefixesKeepOrderAndExcludeTheLiteralEvenInCrowdedBuckets() {
        for (count in listOf(16, 17)) {
            val words = List(count) { "test" + ('a' + it) }
            EnglishInputEngine(words).use { engine ->
                engine.start(publicEditor)
                "test".forEach { engine.handle(EngineKey.Character(it.toString())) }
                check(engine.snapshot.candidates.drop(1).map { it.text } == words.take(7))
                engine.handle(EngineKey.Character("a"))
                check(engine.snapshot.candidates.size == 1 && !engine.snapshot.hasNextPage)
            }
        }
    }

    @Test fun firstPageCoverageAfterThreeKeys() {
        val words = targets()
        val measured = preparedEnglish().use { hits(it, words) }
        val original = EnglishInputEngine(referenceWords()).use { it.start(publicEditor); hits(it, words) }
        val lost = original - measured
        println("quality_en hits=${measured.size}/224 before=${original.size} lost_ids=$lost")
        check(original.size == 112 && lost.isEmpty())
        check(measured.size >= 202)
    }
}
