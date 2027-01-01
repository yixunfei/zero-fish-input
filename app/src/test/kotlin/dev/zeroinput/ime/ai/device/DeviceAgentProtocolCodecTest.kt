package dev.zeroinput.ime.ai.device

import dev.zeroinput.ai.api.AiProtocol
import dev.zeroinput.ai.api.AiProviderError
import dev.zeroinput.ai.api.DeviceActionCall
import dev.zeroinput.ai.api.DeviceActionCatalog
import dev.zeroinput.ai.api.DeviceActionResult
import dev.zeroinput.ai.api.DeviceActionResultStatus
import dev.zeroinput.ai.api.DeviceAgentLimits
import dev.zeroinput.ai.api.DeviceAgentModelRequest
import dev.zeroinput.ai.api.DeviceAgentTurn
import dev.zeroinput.ai.api.DeviceElement
import dev.zeroinput.ai.api.DeviceBounds
import dev.zeroinput.ai.api.DeviceScreenSnapshot
import dev.zeroinput.ai.api.DeviceStage6ToolCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class DeviceAgentProtocolCodecTest {
    private val snapshot = DeviceScreenSnapshot(
        packageName = "com.example.app",
        windowId = 7,
        snapshotId = "snapshot-1",
        elements = listOf(
            DeviceElement(
                ref = "0.0",
                role = "Button",
                label = "Continue",
                text = "Continue",
                bounds = DeviceBounds(0, 0, 100, 80),
                clickable = true,
                longClickable = false,
                scrollable = false,
                editable = false,
                password = false,
                sensitive = false,
                enabled = true,
            ),
        ),
    )

    private val request = DeviceAgentModelRequest(
        task = "Tap Continue",
        targetPackage = snapshot.packageName,
        snapshot = snapshot,
        tools = DeviceActionCatalog.definitions,
    )

    @Test fun onlyTheFinalRequestDisablesToolChoiceAndAsksForASummaryInAllProtocols() {
        val turns = List(DeviceAgentLimits.MAX_MODEL_ROUNDS - 1) { index ->
            val call = DeviceActionCall("call-$index", "click", snapshot.snapshotId, mapOf("element_ref" to "0.0"), index)
            DeviceAgentTurn(call, DeviceActionResult(call.callId, DeviceActionResultStatus.SUCCESS, "Done"))
        }
        for (protocol in AiProtocol.entries) for (last in listOf(false, true)) {
            val history = if (last) turns else turns.dropLast(1)
            val current = DeviceAgentModelRequest(request.task, request.targetPackage, snapshot, request.tools, history)
            val root = JSONObject(DeviceAgentProtocolCodec.encode(current, "fixture", protocol))
            val choice = if (protocol == AiProtocol.ANTHROPIC_MESSAGES)
                root.optJSONObject("tool_choice")?.getString("type") else root.getString("tool_choice")
            assertEquals(last, choice == "none")
            assertEquals(last, root.toString().contains("final round"))
        }
    }

    @Test fun chatTextAndActionsRequireAnAbsentOrIntegerZeroChoiceIndex() {
        for (action in listOf(false, true)) {
            val message = if (action) {
                """{"role":"assistant","tool_calls":[{"id":"call-1","type":"function","function":{"name":"click","arguments":"{\"element_ref\":\"0.0\"}"}}]}"""
            } else """{"role":"assistant","content":"Done"}"""
            val reason = if (action) "tool_calls" else "stop"
            fun decode(index: String?): Boolean {
                val field = index?.let { "\"index\":$it," }.orEmpty()
                val raw = """{"choices":[{$field"finish_reason":"$reason","message":$message}]}"""
                return DeviceAgentProtocolCodec.decode(raw, AiProtocol.CHAT_COMPLETIONS).completed
            }
            for (index in listOf(null, "0")) assertEquals(!action, decode(index))
            for (bad in listOf("1", "-1", "\"0\"", "null", "false", "0.0", "0.5", "4294967296")) {
                assertThrows(AiProviderError.Response::class.java) { decode(bad) }
            }
        }
    }

    @Test fun nestedResponseAndEncodedArgumentsShareTheParserDepthLimit() {
        val nested = "[".repeat(33) + "0" + "]".repeat(33)
        val arguments = """{"element_ref":$nested}"""
        val chat = """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[
            {"id":"call-1","type":"function","function":{"name":"click","arguments":${JSONObject.quote(arguments)}}}
        ]}}]}"""
        val cases = listOf("""{"content":$nested}""" to AiProtocol.ANTHROPIC_MESSAGES, chat to AiProtocol.CHAT_COMPLETIONS)
        cases.forEach { (response, protocol) ->
            assertThrows(AiProviderError.Response::class.java) { DeviceAgentProtocolCodec.decode(response, protocol) }
        }
    }

    @Test
    fun encodingUsesProtocolSpecificToolsAndNoProviderState() {
        for (protocol in AiProtocol.entries) {
            val root = JSONObject(DeviceAgentProtocolCodec.encode(request, "fixture", protocol))
            assertFalse(root.optBoolean("store", false))
            assertFalse(root.getBoolean("stream"))
            assertEquals(if (protocol == AiProtocol.RESPONSES) 2048 else 0, root.optInt("max_output_tokens"))
            assertEquals(if (protocol == AiProtocol.ANTHROPIC_MESSAGES) 2048 else 0, root.optInt("max_tokens"))
            assertFalse(root.has("max_completion_tokens"))
            val tools = root.getJSONArray("tools")
            assertEquals(DeviceActionCatalog.definitions.size, tools.length())
            assertTrue(root.toString().contains("Tap Continue"))
            assertFalse(root.toString().contains("api_key"))
            assertFalse(root.toString().contains("window_id"))
            if (protocol == AiProtocol.ANTHROPIC_MESSAGES) {
                assertTrue(tools.getJSONObject(0).has("input_schema"))
            } else if (protocol == AiProtocol.CHAT_COMPLETIONS) {
                assertTrue(tools.getJSONObject(0).has("function"))
            } else {
                assertEquals("function", tools.getJSONObject(0).getString("type"))
                assertTrue(tools.getJSONObject(0).has("name"))
            }
        }
    }

    @Test
    fun eachProtocolDecodesOneBoundedToolCall() {
        val values = listOf(
            AiProtocol.CHAT_COMPLETIONS to """
                {"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[{"id":"call-1","type":"function","function":{"name":"click","arguments":"{\"element_ref\":\"0.0\"}"}}]}}]}
            """.trimIndent(),
            AiProtocol.RESPONSES to """
                {"status":"completed","output":[{"type":"function_call","call_id":"call-1","name":"click","arguments":"{\"element_ref\":\"0.0\"}"}]}
            """.trimIndent(),
            AiProtocol.ANTHROPIC_MESSAGES to """
                {"type":"message","role":"assistant","stop_reason":"tool_use","content":[{"type":"tool_use","id":"call-1","name":"click","input":{"element_ref":"0.0"}}]}
            """.trimIndent(),
        )
        values.forEach { (protocol, raw) ->
            val response = DeviceAgentProtocolCodec.decode(raw, protocol)
            assertFalse(response.completed)
            assertEquals("click", response.calls.single().toolName)
            assertEquals("0.0", response.calls.single().arguments["element_ref"])
        }
    }

    @Test
    fun eachProtocolEncodesAndDecodesAStage6ToolCall() {
        val tools = DeviceActionCatalog.definitions + DeviceStage6ToolCatalog.definitions
        val stage6Request = DeviceAgentModelRequest(
            task = "Read the selected contact",
            targetPackage = snapshot.packageName,
            snapshot = snapshot,
            tools = tools,
        )
        val responses = listOf(
            AiProtocol.CHAT_COMPLETIONS to """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","content":null,"tool_calls":[{"id":"stage6-1","type":"function","function":{"name":"read_contact","arguments":"{\"display_name\":\"Alice\"}"}}]}}]}""",
            AiProtocol.RESPONSES to """{"status":"completed","output":[{"type":"function_call","call_id":"stage6-1","name":"read_contact","arguments":"{\"display_name\":\"Alice\"}"}]}""",
            AiProtocol.ANTHROPIC_MESSAGES to """{"type":"message","role":"assistant","stop_reason":"tool_use","content":[{"type":"tool_use","id":"stage6-1","name":"read_contact","input":{"display_name":"Alice"}}]}""",
        )

        responses.forEach { (protocol, raw) ->
            val encoded = DeviceAgentProtocolCodec.encode(stage6Request, "fixture", protocol)
            assertTrue(encoded.contains("read_contact"))
            assertTrue(encoded.contains("CONTACTS"))
            val decoded = DeviceAgentProtocolCodec.decode(raw, protocol)
            assertEquals("read_contact", decoded.calls.single().toolName)
            assertEquals("Alice", decoded.calls.single().arguments["display_name"])
        }
    }

    @Test
    fun textOnlyModelResponseCompletesWithoutADeviceAction() {
        val response = DeviceAgentProtocolCodec.decode(
            """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Done","tool_calls":[]}}]}""",
            AiProtocol.CHAT_COMPLETIONS,
        )
        assertTrue(response.completed)
        assertEquals("Done", response.message)
    }

    @Test
    fun chatResponseAcceptsExplicitNullOptionalFieldsIndividuallyAndCombined() {
        val cases = listOf(
            """{"error":null,"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"你好","tool_calls":null}}]}""",
            """{"error":null,"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"你好","function_call":null}}]}""",
            """{"error":null,"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"你好","refusal":null}}]}""",
            """{"error":null,"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"你好"}}]}""",
            """{"id":"x","object":"chat.completion","error":null,"choices":[{"index":0,"finish_reason":"stop","message":{"role":"assistant","content":"你好","tool_calls":null,"function_call":null,"refusal":null}}]}""",
        )
        for (raw in cases) {
            val response = DeviceAgentProtocolCodec.decode(raw, AiProtocol.CHAT_COMPLETIONS)
            assertTrue(response.completed)
            assertEquals("你好", response.message)
            assertTrue(response.calls.isEmpty())
        }
        assertThrows(AiProviderError.Response::class.java) {
            DeviceAgentProtocolCodec.decode(
                """{"error":{"message":"failed"},"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"你好"}}]}""",
                AiProtocol.CHAT_COMPLETIONS,
            )
        }
        assertThrows(AiProviderError.Response::class.java) {
            DeviceAgentProtocolCodec.decode(
                """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"你好","tool_calls":"bad"}}]}""",
                AiProtocol.CHAT_COMPLETIONS,
            )
        }
    }

    @Test
    fun responsesReasoningWithoutEncryptedContentIsSkippedWithoutLosingToolCalls() {
        for (reasoningItem in listOf(
            """{"type":"reasoning","id":"r1"}""",
            """{"type":"reasoning","id":"r1","encrypted_content":null}""",
        )) {
            val raw = """{"status":"completed","error":null,"output":[$reasoningItem,{"type":"function_call","call_id":"call-1","name":"click","arguments":"{\"element_ref\":\"0.0\"}"}]}"""
            val response = DeviceAgentProtocolCodec.decode(raw, AiProtocol.RESPONSES)
            assertFalse(response.completed)
            assertEquals("call-1", response.calls.single().callId)
            assertTrue(response.continuation.isEmpty())
        }
        val withEncrypted = DeviceAgentProtocolCodec.decode(
            """{"status":"completed","output":[{"type":"reasoning","id":"r1","encrypted_content":"opaque"},{"type":"function_call","call_id":"call-1","name":"click","arguments":"{\"element_ref\":\"0.0\"}"}]}""",
            AiProtocol.RESPONSES,
        )
        assertEquals(1, withEncrypted.continuation.size)
        assertEquals("opaque", withEncrypted.continuation.single().encryptedContent)
    }

    @Test
    fun responsesRequestIncludesObservationWhenNoMediaIsPresent() {
        val encoded = DeviceAgentProtocolCodec.encode(request, "fixture", AiProtocol.RESPONSES)
        assertTrue(encoded.contains("observation"))
        assertTrue(encoded.contains("Continue"))
        assertFalse(encoded.contains("\"content\":[]"))
    }

    @Test
    fun unknownToolsDuplicateIdsMalformedJsonAndMissingArgumentsAreRejected() {
        val cases = listOf(
            AiProtocol.CHAT_COMPLETIONS to """{"choices":[{"message":{"tool_calls":[{"id":"x","function":{"name":"delete_everything","arguments":"{}"}}]}}]}""",
            AiProtocol.RESPONSES to """{"output":[{"type":"function_call","call_id":"x","name":"click","arguments":"{\"element_ref\":\"0.0\"}"},{"type":"function_call","call_id":"x","name":"click","arguments":"{\"element_ref\":\"0.0\"}"}]}""",
            AiProtocol.ANTHROPIC_MESSAGES to """{"content":[{"type":"tool_use","id":"x","name":"click","input":{"element_ref":1}}]}""",
            AiProtocol.CHAT_COMPLETIONS to """{"choices":[{"message":{"tool_calls":[{"id":"x","function":{"name":"click","arguments":"not-json"}}]}}]}""",
            AiProtocol.RESPONSES to """{"output":[{"type":"function_call","call_id":"x","name":"click","arguments":"{}"}]}""",
        )
        cases.forEach { (protocol, raw) ->
            assertThrows(AiProviderError.Response::class.java) { DeviceAgentProtocolCodec.decode(raw, protocol) }
        }
    }

    @Test
    fun screenshotBytesAreEncodedOnlyWhenTaskSnapshotContainsThem() {
        val snapshotWithPixels = snapshot.copy(screenshotJpeg = byteArrayOf(1, 2, 3, 4))
        val requestWithPixels = request.copy(snapshot = snapshotWithPixels)
        AiProtocol.entries.forEach { protocol ->
            val encoded = DeviceAgentProtocolCodec.encode(requestWithPixels, "fixture", protocol)
            assertTrue(encoded.contains("screenshot_available"))
            assertTrue(encoded.contains("AQIDBA"))
        }
        val withoutPixels = DeviceAgentProtocolCodec.encode(request, "fixture", AiProtocol.CHAT_COMPLETIONS)
        assertFalse(withoutPixels.contains("image_url"))
    }
}
