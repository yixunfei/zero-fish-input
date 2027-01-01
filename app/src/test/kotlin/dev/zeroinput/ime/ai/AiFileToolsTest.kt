package dev.zeroinput.ime.ai

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class AiFileToolsTest {
    @Test fun searchAndSaveNamesUseTheSameCodePointLimitsAsTheirSchemas() {
        val definitions = AiFileTools.definitions(listOf("file1"))
        val search = AiToolJson.schema(definitions.single { it.name == AiFileTools.SEARCH }.schema)
        val save = AiToolJson.schema(definitions.single { it.name == AiFileTools.SAVE }.schema)
        for (unit in listOf("字", "🙂", "𠀀")) {
            val query = unit.repeat(256)
            fun searchArgs(value: String) = """{"file":"file1","query":"$value","ignore_case":false}"""
            val accepted = AiToolJson.arguments(search, searchArgs(query)).getString("query")
            assertTrue(AiFileTools.search("a$accepted", accepted, false).contains(accepted))
            assertThrows(IllegalArgumentException::class.java) { AiFileTools.search(query, query + unit, false) }
            assertThrows(IllegalArgumentException::class.java) { AiToolJson.arguments(search, searchArgs(query + unit)) }

            val name = "a" + unit.repeat(123) + ".txt"
            fun saveArgs(value: String) = """{"name":"$value","content":"public"}"""
            val output = AiFileTools.output(AiToolJson.arguments(save, saveArgs(name)))
            assertEquals(name, output.name)
            assertEquals("text/plain", output.mime)
            assertThrows(IllegalArgumentException::class.java) { AiFileTools.mimeForName(unit + name) }
            assertThrows(IllegalArgumentException::class.java) { AiToolJson.arguments(save, saveArgs(unit + name)) }
        }
    }

    @Test fun strictSaveEncoderPreservesEmojiAtLimitAndRejectsLoneSurrogates() {
        val content = "a".repeat(16_382) + "😀"
        assertArrayEquals(content.toByteArray(), AiFileTools.encodeOutput(content))
        for (invalid in listOf("\ud800", "\udc00")) {
            assertTrue(runCatching { AiFileTools.encodeOutput(invalid) }.isFailure)
        }
    }

    @Test fun cancellingDocumentsRevokesImmediatelyAndClosesOnCancellationWorker() {
        val work = ArrayDeque<Runnable>()
        val handle = AiDocumentToolHandle(java.util.concurrent.Executor { work.add(it) })
        var closed = 0
        handle.signal.setOnCancelListener { closed++ }
        handle.cancel()
        assertFalse(handle.live())
        assertFalse(handle.beforeWrite { true })
        handle.cancel()
        assertEquals(0, closed)
        work.single().run()
        assertEquals(1, closed)
    }

    @Test fun rejectedCancellationCannotRestoreWritePermission() {
        val handle = AiDocumentToolHandle(java.util.concurrent.Executor {
            throw java.util.concurrent.RejectedExecutionException()
        })
        handle.cancel()
        assertFalse(handle.beforeWrite { true })
        assertFalse(handle.dispatched)
    }

    @Test fun supplementaryFormattingControlsAreVisibleInApprovalText() {
        val tag = String(Character.toChars(0xe0061))
        val visible = AiFileTools.previewLiteral("😀" + tag)
        assertTrue("😀" in visible)
        assertFalse(tag in visible)
        assertTrue("\\udb40\\udc61" in visible)
    }

    @Test fun approvalLiteralEscapesLineAndDirectionControls() {
        val visible = AiFileTools.previewLiteral("a\n\u202eb\u2029c")
        assertTrue(visible.contains("\\n"))
        assertTrue(visible.contains("\\u202e"))
        assertTrue(visible.contains("\\u2029"))
        assertFalse(visible.contains('\u202e'))
    }

    @Test fun excerptsKeepSurrogatePairsWholeAtBothEdges() {
        for (offset in 1..2) assertTrue(AiFileTools.excerpt("A😀B", offset, 1).substringAfter("\n").isEmpty())
        assertTrue(AiFileTools.excerpt("A😀B", 1, 2).endsWith("😀"))
        val text = "😀" + "a".repeat(79) + "B" + "a".repeat(79) + "😀"
        val result = AiFileTools.search(text, "B", false)
        assertTrue(Charsets.UTF_8.newEncoder().canEncode(result))
        assertTrue(text in result)
    }

    @Test fun catalogUsesOnlySelectedFileIdsAndCannotAcceptUrisOrUnknownParameters() {
        val tool = AiFileTools.definitions(listOf("file1")).first()
        val schema = AiToolJson.schema(tool.schema)
        assertEquals("file1", AiToolJson.arguments(schema, """{"file":"file1","offset":0,"length":20}""").getString("file"))
        for (args in listOf("""{"file":"content://private","offset":0,"length":20}""",
            """{"file":"file2","offset":0,"length":20}""", """{"file":"file1","offset":-1,"length":20}""",
            """{"file":"file1","offset":0,"length":3501}""", """{"file":"file1","offset":0.5,"length":20}""")) {
            assertTrue(runCatching { AiToolJson.arguments(schema, args) }.isFailure)
        }
        assertEquals(listOf(AiFileTools.SAVE), AiFileTools.definitions(emptyList()).map { it.name })
    }
    @Test fun literalSearchAndExcerptsAreBoundedAndOutputNamesCannotTraverse() {
        assertTrue(AiFileTools.excerpt("Public text", 0, 6).endsWith("Public"))
        assertTrue(AiFileTools.search("PUBLIC public", "public", true).contains("Matches shown: 2"))
        assertEquals("No literal matches.", AiFileTools.search("public", ".*", false))
        assertTrue(AiFileTools.search("public ".repeat(8_000), "public", true).length <= 4_096)
        assertThrows(IllegalArgumentException::class.java) { AiFileTools.excerpt("public", 99, 1) }
        for (name in listOf("../private.txt", "C:\\private.txt", "/private.txt", "a.exe", "a.txt ", "a\u0000.txt"))
            assertTrue(runCatching { AiFileTools.mimeForName(name) }.isFailure)
        assertEquals("text/markdown", AiFileTools.mimeForName("Public.md"))
    }
}
