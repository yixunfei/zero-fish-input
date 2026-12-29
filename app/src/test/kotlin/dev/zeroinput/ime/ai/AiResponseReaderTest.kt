package dev.zeroinput.ime.ai

import dev.zeroinput.ai.api.AiProviderError
import dev.zeroinput.ai.api.AiProtocol
import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader

class AiResponseReaderTest {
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
