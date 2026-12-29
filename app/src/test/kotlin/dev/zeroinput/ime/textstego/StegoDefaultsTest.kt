package dev.zeroinput.ime.textstego

import android.content.Context
import android.content.res.Configuration
import dev.zeroinput.ime.R
import dev.zeroinput.ime.settings.SettingsRepository
import dev.zeroinput.ime.ui.StegoField
import dev.zeroinput.security.message.*
import java.util.Locale
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class StegoDefaultsTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val preferences get() = context.getSharedPreferences("zeroinput-settings", Context.MODE_PRIVATE)
    @Before fun reset() { preferences.edit().clear().commit() }

    @Test fun pasteSourcesDefaultOnAndExplicitSystemOptOutPersists() {
        val value = SettingsRepository(context).stegoDefaults
        assertEquals(256, value.masterBits)
        assertEquals(listOf(MessageStage(MessageCipher.AES)), value.stages)
        assertTrue(value.vaultPaste); assertTrue(value.systemPaste)
        SettingsRepository(context).stegoDefaults = value.copy(systemPaste = false)
        assertFalse(SettingsRepository(context).stegoDefaults.systemPaste)
    }

    @Test fun nonemptyShortOrPredictablePassphrasesProduceAnAdvisory() {
        for (value in listOf("短", "🐟".repeat(8), "abc".repeat(5), "password12345", "abcdefghijklm", "987654321098")) {
            assertTrue(weakStegoPassphrase(value))
        }
        assertFalse(weakStegoPassphrase(""))
        assertFalse(weakStegoPassphrase("forest violin 麦田 07"))
    }

    @Test fun selectedWidthsAndOrderSurviveRepositoryRecreationWithoutSavingCredentials() {
        val expected = StegoDefaults(264, listOf(MessageStage(MessageCipher.SM4), MessageStage(MessageCipher.AES, 192)), false, true)
        SettingsRepository(context).stegoDefaults = expected
        assertEquals(expected, SettingsRepository(context).stegoDefaults)
        assertEquals(setOf("stego.default-master-bits", "stego.default-stages", "stego.vault-paste", "stego.system-paste"), preferences.all.keys)
    }

    @Test fun namedMappingsSurviveRecreationAndCorruptMappingsFailClosed() {
        val settings = SettingsRepository(context)
        val saved = listOf(NamedMapping("one", listOf("a", "b", "c", "d")),
            NamedMapping("two", listOf("呜", "嗷", "汪", "～")))
        settings.stegoDefaults = settings.stegoDefaults.copy(mappings = saved)
        assertEquals(saved, SettingsRepository(context).stegoDefaults.mappings)
        assertEquals(8, MappingCatalog.choices(context, saved).size)
        preferences.edit().putString("stego.language-mappings", "[[]]").commit()
        assertTrue(settings.stegoDefaults.mappings.isEmpty())
    }

    @Test fun presetNamesAreReservedAndChangingLocaleKeepsCustomChoicesDistinct() {
        fun localized(locale: Locale) = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply { setLocale(locale) })
        val chinese = localized(Locale.SIMPLIFIED_CHINESE)
        val english = localized(Locale.ENGLISH)
        for ((before, after) in listOf(english to chinese, chinese to english)) {
            val name = after.resources.getStringArray(R.array.stego_mapping_names).first()
            val custom = NamedMapping(name, listOf("a", "b", "c", "d"))
            assertTrue(MappingCatalog.nameAvailable(before, name, emptyList(), 0))
            assertFalse(MappingCatalog.nameAvailable(after, name, emptyList(), 0))
            assertFalse(MappingCatalog.nameAvailable(before, name, listOf(custom), 1))
            assertTrue(MappingCatalog.nameAvailable(before, name, listOf(custom), 0))
            val choices = MappingCatalog.choices(after, listOf(custom))
            assertEquals(choices.size, choices.distinctBy { it.name }.size)
            assertEquals(name, choices.first().name)
            assertEquals(after.getString(R.string.stego_mapping_custom, name), choices.last().name)
            assertSame(custom.codec, choices.last().codec)
        }
    }

    @Test fun everyPresetAuthenticatesTheOriginalCoverAndRejectsAnEditedCover() {
        val presets = MappingCatalog.choices(context, emptyList()).map { it.codec }
        val dictionaries = MappingCatalog.dictionaries(context, emptyList())
        val crypto = MessageEnvelope()
        val cover = "public cover"
        val plain = "public example".toCharArray()
        val material = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { it.toByte() })
        MessageCredential(MessageCredentialMode.RANDOM_KEY, material.toCharArray()).use { key ->
            val bytes = crypto.seal(cover.toCharArray(), plain, key, listOf(MessageStage(MessageCipher.AES)), MessageKdf.NONE)
            for (dictionary in presets + dictionaries.filter { it.formatVersion == 1 }) {
                val encoded = dictionary.encode(cover, bytes)
                fun open(text: String): CharArray {
                    val exact = dev.zeroinput.ime.core.stego.LanguageMapping.standard(text, dictionaries)
                    val parsed = dev.zeroinput.ime.core.stego.StegoCarrierCodec.decode(exact)
                    return try { crypto.open(parsed.cover.toCharArray(), parsed.envelope, key) }
                    finally { parsed.envelope.fill(0) }
                }
                assertArrayEquals(plain, open(encoded))
                assertThrows(MessageFailure::class.java) { open(encoded.replace(cover, "public Cover")) }
            }
        }
    }

    @Test fun expandedPresetAlphabetsHalveUniformMappingPayloadAndRetainOldMessages() {
        val current = MappingCatalog.choices(context, emptyList()).map { it.codec }
        val old = MappingCatalog.dictionaries(context, emptyList()).filter { it.formatVersion == 1 }
        assertEquals(6, current.size)
        assertEquals(6, old.size)
        assertTrue(current.all { it.formatVersion == 2 && it.tokens.size == 16 })

        val envelope = ByteArray(256) { it.toByte() }
        for (index in current.indices) {
            val newMessage = current[index].encode("", envelope)
            val oldMessage = old[index].encode("", envelope)
            val oldPayloadBytes = old[index].tokens.sumOf { it.toByteArray(Charsets.UTF_8).size } * envelope.size
            val newPayloadBytes = current[index].tokens.sumOf { it.toByteArray(Charsets.UTF_8).size } * envelope.size / 8
            assertEquals(oldPayloadBytes - newPayloadBytes,
                oldMessage.toByteArray(Charsets.UTF_8).size - newMessage.toByteArray(Charsets.UTF_8).size)
            assertArrayEquals(envelope,
                dev.zeroinput.ime.core.stego.StegoCarrierCodec.decode(
                    dev.zeroinput.ime.core.stego.LanguageMapping.standard(oldMessage, current + old)
                ).envelope)
            assertArrayEquals(envelope,
                dev.zeroinput.ime.core.stego.StegoCarrierCodec.decode(
                    dev.zeroinput.ime.core.stego.LanguageMapping.standard(newMessage, current + old)
                ).envelope)
        }

        val crypto = MessageEnvelope()
        val keyText = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { it.toByte() })
        MessageCredential(MessageCredentialMode.RANDOM_KEY, keyText.toCharArray()).use { key ->
            for (index in current.indices) {
                val sealed = crypto.seal(current[index].binding.toCharArray(), "你好".toCharArray(), key,
                    listOf(MessageStage(MessageCipher.AES)), MessageKdf.NONE)
                try {
                    assertEquals(162, sealed.size)
                    val oldMessage = old[index].encode("", sealed)
                    val newMessage = current[index].encode("", sealed)
                    assertTrue(newMessage.toByteArray(Charsets.UTF_8).size * 100 <
                        oldMessage.toByteArray(Charsets.UTF_8).size * 55)
                } finally { sealed.fill(0) }
            }
        }
    }

    @Test fun malformedOrUnsupportedCipherDefaultsUseOneValidBuiltInCascade() {
        for (raw in listOf("", "1:128,1:256", "7:256", "6:256", "2:128", "1", "1:256,", "1:256,".repeat(20))) {
            preferences.edit().putString("stego.default-stages", raw).commit()
            assertEquals(listOf(MessageStage(MessageCipher.AES)), SettingsRepository(context).stegoDefaults.stages)
        }
    }

    @Test fun invalidDefaultsCannotReplaceAnExistingValidConfiguration() {
        val settings = SettingsRepository(context)
        val initial = settings.stegoDefaults
        for (value in listOf(initial.copy(masterBits = 257), initial.copy(stages = emptyList()),
                initial.copy(stages = initial.stages + initial.stages))) {
            try { settings.stegoDefaults = value; fail("Invalid defaults must reject") } catch (_: IllegalArgumentException) { }
            assertEquals(initial, settings.stegoDefaults)
        }
    }

    @Test fun wrongPreferenceTypesDoNotGrantSystemPasteOrCrash() {
        preferences.edit().putString("stego.default-master-bits", "bad").putInt("stego.default-stages", 4)
            .putString("stego.system-paste", "true").putString("stego.vault-paste", "true").commit()
        val defaults = SettingsRepository(context).stegoDefaults
        assertEquals(256, defaults.masterBits); assertEquals(1, defaults.stages.size)
        assertFalse(defaults.systemPaste || defaults.vaultPaste)
    }

    @Test fun textPasteChecksUtf8BudgetWithoutTruncatingOrAcceptingCredentials() {
        assertTrue(StegoPastePolicy.accepts(StegoField.SECRET, "中".repeat(682)))
        assertFalse(StegoPastePolicy.accepts(StegoField.SECRET, "中".repeat(683)))
        assertTrue(StegoPastePolicy.accepts(StegoField.SECRET, "x".repeat(2048)))
        assertFalse(StegoPastePolicy.accepts(StegoField.SECRET, "x".repeat(2049)))
        assertTrue(StegoPastePolicy.accepts(StegoField.COVER, "中".repeat(512)))
        assertFalse(StegoPastePolicy.accepts(StegoField.COVER, "x".repeat(513)))
        for (field in StegoField.entries) {
            assertFalse(StegoPastePolicy.accepts(field, "bad\u0000text"))
            assertFalse(StegoPastePolicy.accepts(field, "\uD800"))
            assertFalse(StegoPastePolicy.accepts(field, ""))
        }
        assertFalse(StegoPastePolicy.accepts(StegoField.CREDENTIAL, "key"))
        assertFalse(StegoPastePolicy.accepts(StegoField.KEY_BITS, "256"))
    }
}
