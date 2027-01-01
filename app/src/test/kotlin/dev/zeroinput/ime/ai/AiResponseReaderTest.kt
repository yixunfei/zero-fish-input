package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.AiProviderError
import dev.zeroinput.ai.api.AiProtocol
import dev.zeroinput.ai.api.AiResponseFailure
import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader

class AiResponseReaderTest {
    @Test fun explicitChatRolesMustBeAssistantEvenAfterAnEarlierValidDelta() {
        for (json in listOf(true, false)) {
            val emitted = mutableListOf<String>()
            fun read(role: String?): String {
                val field = role?.let { "\"role\":$it," }.orEmpty()
                val key = if (json) "message" else "delta"
                val payload = """{"choices":[{"$key":{$field"content":"echo"},"finish_reason":"stop"}]}"""
                val first = """{"choices":[{"delta":{"role":"assistant","content":"first"}}]}"""
                val wire = if (json) payload else "data: $first\n\ndata: $payload\n\ndata: [DONE]\n\n"
                return AiProtocolResponse.read(AiProtocol.CHAT_COMPLETIONS, json, StringReader(wire).buffered(),
                    { false }, emit = { emitted += it })
            }
            val expected = if (json) "echo" else "firstecho"
            assertEquals(expected, read(null))
            assertEquals(expected, read("\"assistant\""))
            for (role in listOf("\"user\"", "\"system\"", "\"tool\"", "null", "false", "1", "{}", "[]")) {
                emitted.clear()
                val failure = assertThrows(AiProviderError.Response::class.java) { read(role) }
                assertEquals(AiResponseFailure.INVALID, failure.reason)
                assertEquals(if (json) emptyList() else listOf("first"), emitted)
            }
        }
    }

    @Test fun normalChatStopWithOnlyWhitespaceOrReasoningReportsAnEmptyAnswer() {
        for (json in listOf(true, false)) {
            fun read(body: String, terminal: String = "stop", done: Boolean = true): String {
                val key = if (json) "message" else "delta"
                val payload = """{"choices":[{"$key":$body,"finish_reason":"$terminal"}]}"""
                val wire = if (json) payload else "data: $payload\n\n" + if (done) "data: [DONE]\n\n" else ""
                return AiProtocolResponse.read(AiProtocol.CHAT_COMPLETIONS, json, StringReader(wire).buffered(), { false })
            }
            assertEquals(" OK ", read("""{"content":" OK "}"""))
            val blank = """{"content":" \t "}"""
            for (body in listOf(blank, """{"content":""}""", """{"reasoning_content":"details"}""",
                """{"content":null,"reasoning":"details"}""")) {
                val error = assertThrows(AiProviderError.Response::class.java) { read(body) }
                assertEquals(AiResponseFailure.EMPTY, error.reason)
            }
            assertEquals(AiResponseFailure.INVALID,
                assertThrows(AiProviderError.Response::class.java) { read(blank, "content_filter") }.reason)
            assertEquals(AiResponseFailure.INVALID,
                assertThrows(AiProviderError.Response::class.java) { read("""{"content":23}""") }.reason)
            if (!json) assertEquals(AiResponseFailure.INVALID,
                assertThrows(AiProviderError.Response::class.java) { read(blank, done = false) }.reason)
        }
    }

    @Test fun singleChatChoiceAcceptsOnlyAnAbsentIndexOrIntegerZeroInBothFormats() {
        for (json in listOf(true, false)) {
            fun read(index: String?): String {
                val field = index?.let { "\"index\":$it," }.orEmpty()
                val key = if (json) "message" else "delta"
                val payload = """{"choices":[{$field"$key":{"content":"answer"},"finish_reason":"stop"}]}"""
                val wire = if (json) payload else "data: $payload\n\ndata: [DONE]\n\n"
                return AiProtocolResponse.read(AiProtocol.CHAT_COMPLETIONS, json, StringReader(wire).buffered(), { false })
            }
            assertEquals("answer", read(null))
            assertEquals("answer", read("0"))
            for (bad in listOf("1", "-1", "\"0\"", "null", "false", "0.0", "0.5", "4294967296")) {
                assertThrows(AiProviderError.Response::class.java) { read(bad) }
            }
        }
    }

    @Test fun nestingChecksIgnoreEscapedQuotesAndBracketsInsideStrings() {
        val id = "[".repeat(40) + "\\\"" + "]".repeat(40)
        val wire = org.json.JSONObject().put("data", org.json.JSONArray().put(org.json.JSONObject().put("id", id))).toString()
        assertEquals(listOf(id), AiResponseReader.models(StringReader(wire), { false }))
    }

    @Test fun deeplyNestedModelCatalogFailsBeforeRecursiveParsing() {
        val wire = "{\"data\":" + "[".repeat(10_000) + "0" + "]".repeat(10_000) + "}"
        assertThrows(AiProviderError.Response::class.java) { AiResponseReader.models(StringReader(wire), { false }) }
    }

    @Test fun commentAndSingleQuoteExtensionsCannotBypassNestingValidation() {
        for (wire in listOf("{\"data\":/* } */[]}", "{'data':[]}", "{# }\n\"data\":[]}")) {
            assertThrows(AiProviderError.Response::class.java) { AiResponseReader.models(StringReader(wire), { false }) }
        }
    }

    @Test fun emptyModelCatalogIsAValidResponse() {
        assertTrue(AiResponseReader.models(StringReader("""{"data":[]}"""), { false }).isEmpty())
    }

    @Test fun malformedOversizedAndCoercedModelListsFailClosed() {
        for (wire in listOf("{}", "{\"data\":[{\"id\":42}]}",
            "{\"data\":[{\"id\":\" \"}]}", "{\"data\":[{\"id\":\"x\\n\"}]}",
            "{\"data\":[{\"id\":\"x\"}]} trailing", "x".repeat(512 * 1024 + 1))) {
            assertThrows(AiProviderError.Response::class.java) { AiResponseReader.models(StringReader(wire), { false }) }
        }
        assertThrows(InterruptedException::class.java) { AiResponseReader.models(StringReader("{}"), { true }) }
    }
}
