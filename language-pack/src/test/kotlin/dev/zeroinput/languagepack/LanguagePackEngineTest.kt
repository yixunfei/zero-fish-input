package dev.zeroinput.languagepack

import dev.zeroinput.engine.api.EditorContext
import dev.zeroinput.engine.api.EngineKey
import dev.zeroinput.engine.api.InputLanguage
import dev.zeroinput.engine.api.SymbolCodeEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class LanguagePackEngineTest {
    @Test fun classificationMatchesPackShortcutEditing() {
        val directory = Files.createTempDirectory("pack-shortcut").toFile()
        try {
            val dictionary = File(directory, "test.txt").apply { writeText("a-b\tfirst\na_b\tsecond") }
            val manifest = LanguagePackManifest(1, "shortcut", "Shortcut", "en", "1", "shortcut",
                listOf(LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length())))
            LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create().use { engine ->
                for ((shortcut, candidate) in listOf("a-b" to "first", "a_b" to "second")) {
                    engine.start(EditorContext(InputLanguage.ENGLISH, false, false, null))
                    shortcut.forEach { ch ->
                        assertTrue(engine.acceptsCompositionCharacter(ch))
                        engine.handle(EngineKey.Character(ch.toString()))
                    }
                    assertEquals(shortcut, engine.snapshot.composition)
                    assertFalse(engine.acceptsCompositionCharacter('!'))
                    assertEquals(shortcut + "!", engine.handle(EngineKey.Character("!")).committedText)
                    shortcut.forEach { engine.handle(EngineKey.Character(it.toString())) }
                    val row = engine.snapshot.candidates.indexOfFirst { it.text == candidate }
                    assertTrue(row > 0)
                    assertEquals(candidate, engine.selectCandidate(row).committedText)
                }
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun englishPackKeepsOriginalCaseAndExpandsOnlyExplicitSelections() {
        val directory = Files.createTempDirectory("pack-english").toFile()
        try {
            val file = File(directory, "test.txt").apply { writeText("hel\thello\nhel\thel\n") }
            val manifest = LanguagePackManifest(1, "english", "English", "en-US", "1", "english",
                listOf(LanguagePackFile(file.name, sha256(file), file.length())))
            LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create().use { engine ->
                engine.start(EditorContext(InputLanguage.ENGLISH, false, false, null))
                for (typed in listOf("Hel", "HEL", "hel")) {
                    fun type() = typed.forEach { engine.handle(EngineKey.Character(it.toString())) }
                    type()
                    assertEquals(typed, engine.snapshot.candidates.first().text)
                    assertEquals(1, engine.snapshot.candidates.count { it.text == typed })
                    assertEquals("$typed ", engine.handle(EngineKey.Space).committedText)
                    type()
                    assertEquals("$typed.", engine.handle(EngineKey.Character(".")).committedText)
                    type()
                    assertEquals("hello", engine.selectCandidate(1).committedText)
                }
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun exactMatchLeadsChineseConfirmationAndFollowsEnglishLiteralEvenWithRoomLeft() {
        val directory = Files.createTempDirectory("pack-exact").toFile()
        try {
            val file = File(directory, "test.txt").apply { writeText("aa\tstart\na\tshort\n") }
            for (language in InputLanguage.entries) {
                val chinese = language == InputLanguage.CHINESE
                val tag = if (chinese) "zh" else "en"
                val manifest = LanguagePackManifest(1, "test", "Test", tag, "1", "test",
                    listOf(LanguagePackFile(file.name, sha256(file), file.length())))
                LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create().use { engine ->
                    engine.start(EditorContext(language, false, false, null))
                    val a = EngineKey.Character("a")
                    val expected = if (chinese) listOf("short", "start") else listOf("a", "short", "start")
                    engine.handle(a)
                    engine.handle(a)
                    assertEquals(expected, engine.handle(EngineKey.Backspace).snapshot.candidates.map { it.text })
                    assertEquals("short", engine.selectCandidate(expected.indexOf("short")).committedText)
                    engine.handle(a)
                    assertEquals(if (chinese) "short " else "a ", engine.handle(EngineKey.Space).committedText)
                    engine.handle(a)
                    assertEquals(if (chinese) "short." else "a.", engine.handle(EngineKey.Character(".")).committedText)
                }
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun multiSyllableRimeRowsUseTheirReadingAsTheShortcut() {
        val directory = Files.createTempDirectory("pack-syllables").toFile()
        try {
            val file = File(directory, "test.dict.yaml").apply {
                writeText("---\nname: public\n...\n你好\tni hao\t50\n")
            }
            val manifest = LanguagePackManifest(1, "reading", "Reading", "zh", "1", "reading",
                listOf(LanguagePackFile(file.name, sha256(file), file.length())))
            LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create().use { engine ->
                engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                "nihao".forEach { engine.handle(EngineKey.Character(it.toString())) }
                assertEquals("你好", engine.selectCandidate(0).committedText)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun `each prefix keeps only the first eight unique candidates`() {
        val directory = Files.createTempDirectory("zeroinput-pack-prefix-limit").toFile()
        try {
            val dictionary = File(directory, "dictionary.txt").apply {
                writeText((0 until 12).joinToString("\n") { "n${('a'.code + it).toChar()}\tvalue-$it" })
            }
            val manifest = LanguagePackManifest(
                1, "prefix-limit", "Prefix limit", "zh", "1", "prefix-limit",
                listOf(LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length())),
            )
            val engine = LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create()
            engine.start(EditorContext(InputLanguage.CHINESE, false, true, "fixture"))
            engine.handle(EngineKey.Character("n"))

            assertEquals((0 until 8).map { "value-$it" }, engine.snapshot.candidates.map { it.text })
        } finally { directory.deleteRecursively() }
    }

    @Test fun untypeableRowsDoNotTakePrefixSlotsOrHideAValidLongerCode() {
        val directory = Files.createTempDirectory("pack-prefix").toFile()
        try {
            val dictionary = File(directory, "dictionary.txt").apply {
                writeText("a.b\t丙\na９b\t错\na١b\t误\n" + (1..8).joinToString("") { "a$it\t前$it\n" } + "a-b\t丁\n")
            }
            val manifest = LanguagePackManifest(1, "prefix", "Prefix", "zh", "1", "prefix",
                listOf(LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length())))
            LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create().use { engine ->
                engine.start(EditorContext(InputLanguage.CHINESE, false, true, null))
                engine.handle(EngineKey.Character("a"))
                assertEquals((1..8).map { "前$it" }, engine.snapshot.candidates.map { it.text })
                val codes = engine as SymbolCodeEngine
                assertTrue(codes.continuesCodeWithSymbol('-'))
                assertTrue(codes.continuesCodeWithSymbol('8'))
                for (digit in listOf('９', '١', '१')) {
                    assertFalse(engine.acceptsCompositionCharacter(digit))
                    assertFalse(codes.continuesCodeWithSymbol(digit))
                }
                assertFalse(codes.continuesCodeWithSymbol('_'))
                assertFalse(codes.continuesCodeWithSymbol('.'))
                engine.handle(EngineKey.Character("-"))
                engine.handle(EngineKey.Character("b"))
                assertEquals("丁", engine.selectCandidate(0).committedText)
                assertFalse(codes.continuesCodeWithSymbol('-'))
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun yamlHeaderAloneCannotActivateDictionary() {
        val directory = Files.createTempDirectory("zeroinput-header").toFile()
        try {
            val dictionary = File(directory, "public.dict.yaml")
            fun available(body: String): Boolean {
                dictionary.writeText(body)
                val manifest = LanguagePackManifest(1, "header", "Header", "zh", "1", "header",
                    listOf(LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length())))
                return LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).isAvailable()
            }
            val header = "---\nname: example\nversion: 1\n"
            assertFalse(available(header))
            assertFalse(available(header + "...\n"))
            assertTrue(available(header + "...\nni\t你\n"))
            assertFalse(available(header + "...\n你好\t\t50\n"))
            assertFalse(available(header + "...\n.hidden\t公开词\n"))
        } finally { directory.deleteRecursively() }
    }

    @Test fun `composition remains bounded when a pack receives excessive input`() {
        val directory = Files.createTempDirectory("zeroinput-pack-bound").toFile()
        try {
            val dictionary = File(directory, "dictionary.txt").apply { writeText("a\tA\n") }
            val manifest = LanguagePackManifest(1, "bounded", "Bounded", "en", "1", "bounded",
                listOf(LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length())))
            val engine = LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create()
            engine.start(EditorContext(InputLanguage.ENGLISH, false, false, "fixture", predictionsAllowed = true))
            repeat(128) { engine.handle(EngineKey.Character("a")) }
            val rejected = engine.handle(EngineKey.Character("a"))
            assertFalse(rejected.consumed)
            assertEquals(128, engine.snapshot.rawInput.length)
        } finally { directory.deleteRecursively() }
    }
    @Test fun `no predictions disables English expansion but retains Chinese conversion`() {
        val directory = Files.createTempDirectory("zeroinput-pack-predictions").toFile()
        try {
            val dictionary = File(directory, "dictionary.txt").apply { writeText("hel\thello\nni\t你\n") }
            for (language in InputLanguage.entries) {
                val chinese = language == InputLanguage.CHINESE
                val manifest = LanguagePackManifest(1, "test-predictions", "Test predictions", if (chinese) "zh" else "en",
                    "1", "zeroinput.dictionary.predictions",
                    listOf(LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length())))
                val engine = LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create()
                engine.start(EditorContext(language, false, false, null, predictionsAllowed = false))
                (if (chinese) "ni" else "hel").forEach { engine.handle(EngineKey.Character(it.toString())) }
                assertEquals(!chinese, engine.snapshot.candidates.isEmpty())
                assertEquals(if (chinese) "你 " else "hel ", engine.handle(EngineKey.Space).committedText)
                engine.close()
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun `enabled text dictionary becomes an input engine`() {
        val directory = Files.createTempDirectory("zeroinput-pack").toFile()
        try {
            val dictionary = File(directory, "dictionary.txt").apply {
                writeText("ni\t你\nnihao\t你好\n")
            }
            val manifest = LanguagePackManifest(
                formatVersion = 1,
                id = "test-pack",
                displayName = "测试语言包",
                languageTag = "zh-CN",
                version = "1",
                engineId = "zeroinput.dictionary",
                files = listOf(
                    LanguagePackFile(
                        path = dictionary.name,
                        sha256 = sha256(dictionary),
                        size = dictionary.length(),
                    ),
                ),
            )
            val factory = LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory))

            assertTrue(factory.isAvailable())
            val engine = factory.create()
            engine.start(EditorContext(InputLanguage.CHINESE, false, true, "test"))
            engine.handle(EngineKey.Character("n"))
            val update = engine.handle(EngineKey.Character("i"))

            assertEquals(listOf("你", "你好"), update.snapshot.candidates.map { it.text })
            assertEquals("ni", engine.handle(EngineKey.Enter).committedText)
            assertFalse(engine.snapshot.isComposing)
            assertFalse(engine.handle(EngineKey.Enter).consumed)
            engine.handle(EngineKey.Character("q"))
            assertEquals("q", engine.handle(EngineKey.Enter).committedText)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `unsupported symbols are returned to the editor instead of being composed`() {
        val directory = Files.createTempDirectory("zeroinput-pack-symbol").toFile()
        try {
            val dictionary = File(directory, "dictionary.txt").apply { writeText("ni\t你\n") }
            val manifest = LanguagePackManifest(
                formatVersion = 1,
                id = "test-pack-symbol",
                displayName = "测试语言包",
                languageTag = "zh-CN",
                version = "1",
                engineId = "zeroinput.dictionary.symbol",
                files = listOf(
                    LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length()),
                ),
            )
            val engine = LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create()
            engine.start(EditorContext(InputLanguage.CHINESE, false, true, "test"))

            val update = engine.handle(EngineKey.Character("¥"))

            assertEquals("¥", update.committedText)
            assertTrue(update.snapshot.candidates.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `top level JSON array dictionary becomes candidates`() {
        val directory = Files.createTempDirectory("zeroinput-pack-json-array").toFile()
        try {
            val dictionary = File(directory, "dictionary.json").apply {
                writeText(
                    """
                    [
                      {"shortcut":"ni","value":"你"},
                      {"shortcut":"nihao","value":"你好"}
                    ]
                    """.trimIndent(),
                )
            }
            val manifest = LanguagePackManifest(
                formatVersion = 1,
                id = "test-pack-json-array",
                displayName = "JSON 数组语言包",
                languageTag = "zh-CN",
                version = "1",
                engineId = "zeroinput.dictionary.json-array",
                files = listOf(
                    LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length()),
                ),
            )
            val engine = LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).create()
            engine.start(EditorContext(InputLanguage.CHINESE, false, true, "test"))

            engine.handle(EngineKey.Character("n"))
            val update = engine.handle(EngineKey.Character("i"))

            assertEquals(listOf("你", "你好"), update.snapshot.candidates.map { it.text })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `unsupported language tag is not registered as an English engine`() {
        val directory = Files.createTempDirectory("zeroinput-pack-unsupported").toFile()
        try {
            val dictionary = File(directory, "dictionary.txt").apply { writeText("kana\tかな\n") }
            val manifest = LanguagePackManifest(
                formatVersion = 1,
                id = "test-pack-unsupported",
                displayName = "Unsupported pack",
                languageTag = "ja-JP",
                version = "1",
                engineId = "zeroinput.dictionary.unsupported",
                files = listOf(
                    LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length()),
                ),
            )
            val factory = LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory))

            assertFalse(factory.isAvailable())
            assertTrue(factory.descriptor.languages.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun oversizedOrOverfieldedTextRejectsTheWholeDictionaryBeforeSplitting() {
        for (payload in listOf("a\t".repeat(4_000_000), "a ".repeat(2_000_000),
            "a\t".repeat(17), "a ".repeat(17))) {
            val directory = Files.createTempDirectory("pack-line-boundary").toFile()
            try {
                val dictionary = File(directory, "dictionary.txt").apply { writeText("ni\t你\n" + payload) }
                val manifest = LanguagePackManifest(1, "bounded-pack", "Bounded pack", "zh-CN", "1",
                    "bounded.dictionary", listOf(LanguagePackFile(dictionary.name, sha256(dictionary), dictionary.length())))
                assertFalse(LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory)).isAvailable())
            } finally { directory.deleteRecursively() }
        }
    }

    @Test fun tabSeparatedRowsKeepEmptyColumnsBeforeWhitespaceAndFrequencyHandling() {
        val directory = Files.createTempDirectory("pack-columns").toFile()
        try {
            for (ext in listOf("txt", "yaml")) {
                val file = File(directory, "dictionary.$ext")
                fun factory(rows: String): LanguagePackEngineFactory {
                    val header = if (ext == "yaml") "---\nname: fixture\n...\n" else ""
                    file.writeText(header + rows)
                    val manifest = LanguagePackManifest(1, "test", "Fixture", "zh", "1", "fixture",
                        listOf(LanguagePackFile(file.name, sha256(file), file.length())))
                    return LanguagePackEngineFactory(InstalledLanguagePack(manifest, directory))
                }
                val bad = listOf("\tguo\t100", " \tguo\t101", "\t\tguo\t102", "\uFEFF \tguo\t103",
                    "guo\t\t104", "guo\t  \t105", "guo shifted\t", "guo=shifted\t ")
                    .joinToString("\r\n", postfix = "\r\n")
                assertFalse(factory(bad).isAvailable())
                factory(bad + "\uFEFF 国 \t guo \t100\n  ni  你\nhao=好\nma:吗\n").create().use { engine ->
                    engine.start(EditorContext(InputLanguage.CHINESE, false, false, null))
                    for ((code, text) in mapOf("guo" to "国", "ni" to "你", "hao" to "好", "ma" to "吗")) {
                        engine.reset()
                        code.forEach { engine.handle(EngineKey.Character(it.toString())) }
                        assertEquals(listOf(text), engine.snapshot.candidates.map { it.text })
                    }
                }
            }
        } finally { directory.deleteRecursively() }
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes())
        .joinToString("") { "%02x".format(it) }
}
