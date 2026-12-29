package dev.zeroinput.ime.ai.device

import android.app.Application
import android.content.res.Configuration
import dev.zeroinput.ai.api.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DeviceAgentReviewTest {
    @Test fun taskApprovalUsesLocalizedNamesForEachEnabledCapabilityAndItsActions() {
        val selected = setOf(DeviceStage6Capability.CALENDAR, DeviceStage6Capability.TELEPHONY)
        val policy = DeviceAgentPolicy(enabled = true, disclosureAccepted = true, stage6DisclosureAccepted = true,
            scope = DeviceCapabilityScope.FULL_SUPPORT, stage6Capabilities = selected)
        val app = RuntimeEnvironment.getApplication()
        for (locale in listOf(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH)) {
            val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
            val labels = DeviceAgentDescriptions(app.createConfigurationContext(config))
            val detail = labels.task("Fixture", "public.fixture", policy)
            for (capability in selected) {
                assertTrue(labels.stage6Capability(capability) in detail)
                assertFalse(capability.name in detail)
                for (operation in DeviceStage6Catalog.operations.getValue(capability)) {
                    assertTrue(labels.stage6Operation(capability, operation) in detail)
                    assertFalse(operation.name in detail)
                }
            }
            assertFalse(labels.stage6Capability(DeviceStage6Capability.CAMERA) in detail)
        }
    }

    @Test fun contactAndCalendarTargetsAreAddressableBeforeApproval() {
        fun valid(name: String, vararg args: Pair<String, String>) =
            DeviceActionArguments.valid(DeviceActionCatalog.require(name), mapOf(*args))
        assertTrue(valid("create_contact", "display_name" to "a".repeat(128)))
        assertTrue(valid("read_calendar_event", "title" to "a", "start_epoch_ms" to "1000"))
        assertFalse(valid("read_calendar_event", "title" to "a\tb", "start_epoch_ms" to "1000"))
        val longName = "a".repeat(129)
        assertFalse(valid("create_contact", "display_name" to longName))
        assertFalse(valid("update_contact", "display_name" to "a", "new_display_name" to longName))
        assertFalse(valid("delete_contact", "display_name" to longName))
        assertFalse(valid("read_contact", "display_name" to longName))
        assertFalse(valid("read_contact", "display_name" to "a\nb"))
        assertFalse(DeviceStage6Target.validId("a\nb"))
        for (time in listOf("0", "test", "9223372036854775808")) {
            assertFalse(valid("read_calendar_event", "title" to "a", "start_epoch_ms" to time))
            assertFalse(valid("delete_calendar_event", "title" to "a", "start_epoch_ms" to time))
            assertFalse(valid("update_calendar_event", "title" to "a", "start_epoch_ms" to time, "new_title" to "b"))
        }
    }
    @Test fun strictSchemasRequireAllKeys() {
        val frame = DeviceScreenSnapshot("dev.zeroinput.fixture", 1, elements = emptyList())
        val request = DeviceAgentModelRequest("test", frame.packageName, frame,
            DeviceActionCatalog.definitions + DeviceStage6ToolCatalog.definitions)
        val encoded = dev.zeroinput.ime.ai.device.DeviceAgentProtocolCodec.encode(request, "test", AiProtocol.RESPONSES)
        val items = JSONObject(encoded).getJSONArray("tools")
        val affected = (0 until items.length()).map { items.getJSONObject(it) }.filter { tool ->
            val schema = tool.getJSONObject("parameters")
            val optional = schema.getJSONObject("properties").length() > schema.getJSONArray("required").length()
            assertEquals(!optional, tool.getBoolean("strict"))
            optional
        }.map { it.getString("name") }.toSet()
        assertEquals(setOf("create_contact", "create_calendar_event", "update_calendar_event"), affected)
    }

    @Test fun calendarUpdateKeepsTheExactLookupKeyAndWholeCodePoints() {
        val key = "Original"
        val title = "x".repeat(127)
        val description = "y".repeat(254) + "😀"
        val original = DeviceActionCall("one", "update_calendar_event", "frame", mapOf(
            "title" to key, "new_title" to title + "😀", "start_epoch_ms" to "1000",
            "description" to description + "z",
        ), 0)
        val prepared = DeviceCalendarWrite.forApproval(original)
        assertEquals(key, prepared.arguments["title"])
        assertEquals(title, prepared.arguments["new_title"])
        assertEquals(description, prepared.arguments["description"])
    }

    @Test fun stage6ReadAndWriteReviewsShowAllFieldsAndTargetInBothLanguages() {
        val snapshot = DeviceScreenSnapshot("com.example.app", 1, "frame", emptyList())
        val description = "s".repeat(161)
        val app = RuntimeEnvironment.getApplication()
        for (locale in listOf(Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH)) {
            val config = Configuration(app.resources.configuration).apply { setLocale(locale) }
            val text = DeviceAgentDescriptions(app.createConfigurationContext(config))
            val contact = DeviceActionCall("one", "read_contact", "frame", mapOf("display_name" to "Alice"), 0)
            val event = DeviceActionCall("two", "update_calendar_event", "frame", mapOf(
                "title" to "Public", "description" to description, "start_epoch_ms" to "1000",
            ), 0)
            val phone = mapOf("phone_number" to "123")
            val dial = text.action(DeviceActionCall("three", "place_call", "frame", phone, 0), snapshot)
            assertTrue((if (locale == Locale.ENGLISH) "Place call" else "拨打电话") in dial && "123" in dial)
            val sms = text.action(DeviceActionCall("four", "send_sms", "frame",
                phone + ("body" to "fixture"), 0), snapshot)
            assertTrue((if (locale == Locale.ENGLISH) "Send SMS" else "发送短信") in sms)
            for ((call, field) in listOf(contact to "Alice", event to description)) {
                val detail = text.action(call, snapshot)
                assertTrue(field in detail)
                assertTrue(snapshot.packageName in detail)
                assertTrue((if (locale == Locale.ENGLISH) "Target app" else "目标应用") in detail)
            }
        }
    }

    @Test fun platformJsonCannotCoerceNonStringsIntoAnswersOrToolCalls() {
        for (value in listOf("1", "true", "{}", "[]")) {
            val cases = listOf(
                AiProtocol.CHAT_COMPLETIONS to """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":$value}}]}""",
                AiProtocol.RESPONSES to """{"status":"completed","output":[{"type":"message","role":"assistant","content":[{"type":"output_text","text":$value}]}]}""",
                AiProtocol.ANTHROPIC_MESSAGES to """{"type":"message","role":"assistant","stop_reason":"end_turn","content":[{"type":"text","text":$value}]}""",
                AiProtocol.CHAT_COMPLETIONS to """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[{"id":$value,"type":"function","function":{"name":"back","arguments":"{}"}}]}}]}""",
            )
            for ((protocol, body) in cases) {
                assertThrows(AiProviderError.Response::class.java) { DeviceAgentProtocolCodec.decode(JSONObject(body), protocol) }
            }
        }
        val reply = """{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"Done","tool_calls":null}}]}"""
        assertTrue(DeviceAgentProtocolCodec.decode(JSONObject(reply), AiProtocol.CHAT_COMPLETIONS).completed)
    }

    @Test fun physicalScrollNeverSubstitutesGenericForwardOrBackward() {
        val directions = mapOf(
            "left" to android.R.id.accessibilityActionScrollLeft,
            "right" to android.R.id.accessibilityActionScrollRight,
            "up" to android.R.id.accessibilityActionScrollUp,
            "down" to android.R.id.accessibilityActionScrollDown,
        )
        for ((direction, id) in directions) {
            assertEquals(id, deviceScrollAction(direction, directions.values))
            assertNull(deviceScrollAction(direction, directions.values - id))
        }
        assertNull(deviceScrollAction("forward", directions.values))
        assertNull(deviceScrollAction("backward", directions.values))
        assertNull(deviceScrollAction("other", directions.values))
    }

    @Test fun writeAloneOnlySufficesForContactCreation() {
        for (entry in DeviceStage6ToolCatalog.entries) {
            val required = recordPermissions(entry.capability, entry.operation)
            if (entry.capability !in setOf(DeviceStage6Capability.CONTACTS, DeviceStage6Capability.CALENDAR)) continue
            val read = entry.operation == DeviceStage6Operation.READ
            assertEquals(read || entry.definition.name != "create_contact", required.any { it.contains("READ_") })
            assertEquals(!read, required.any { it.contains("WRITE_") })
        }
    }

    @Test fun pickerUsesBothModelAndProtocolCapabilities() {
        val policy = DeviceAgentPolicy(enabled = true, disclosureAccepted = true, stage6DisclosureAccepted = true,
            scope = DeviceCapabilityScope.ALLOWLIST, stage6Capabilities = setOf(DeviceStage6Capability.MEDIA))
        val profile = dev.zeroinput.userdata.AiProviderProfile("test", "test", "https://example.com", "",
            listOf("m"), "m", setOf("m"), setOf("m"), AiProtocol.RESPONSES)
        val media = DeviceModelMedia.from(profile)
        assertTrue("image/jpeg" in DeviceAttachmentTypes.allowed(policy, media))
        assertNull(DeviceAttachmentTypes.permitted(policy, "audio/wav", media))
        assertTrue(DeviceAttachmentTypes.allowed(policy, DeviceModelMedia.from(null)).isEmpty())
        val audio = DeviceModelMedia.from(profile.copy(protocol = AiProtocol.CHAT_COMPLETIONS, imageModels = emptySet()))
        assertTrue("audio/wav" in DeviceAttachmentTypes.allowed(policy, audio))
        assertNull(DeviceAttachmentTypes.permitted(policy, "image/jpeg", audio))
    }

    @Test fun documentPickerAndLaunchUseTheCurrentGrantedCategory() {
        val model = DeviceModelMedia(images = true, audio = true)
        val files = DeviceAgentPolicy(enabled = true, disclosureAccepted = true, stage6DisclosureAccepted = true,
            scope = DeviceCapabilityScope.ALLOWLIST,
            stage6Capabilities = setOf(DeviceStage6Capability.FILES))
        val media = files.copy(stage6Capabilities = setOf(DeviceStage6Capability.MEDIA))
        assertEquals(listOf("text/plain"), DeviceAttachmentTypes.allowed(files, model).toList())
        assertTrue("image/jpeg" in DeviceAttachmentTypes.allowed(media, model))
        assertFalse("text/plain" in DeviceAttachmentTypes.allowed(media, model))
        assertNull(DeviceAttachmentTypes.permitted(files, "image/jpeg", model))
        assertNull(DeviceAttachmentTypes.permitted(media, "text/plain", model))
        assertEquals(DeviceStage6Capability.MEDIA, DeviceAttachmentTypes.permitted(media, "image/jpeg", model))
        assertEquals(DeviceStage6Capability.FILES, DeviceAttachmentTypes.permitted(files, "text/plain", model))
        assertNull(DeviceAttachmentTypes.permitted(files.copy(enabled = false), "text/plain", model))
        assertNull(DeviceAttachmentTypes.permitted(media, "video/mp4", model))
    }
}
