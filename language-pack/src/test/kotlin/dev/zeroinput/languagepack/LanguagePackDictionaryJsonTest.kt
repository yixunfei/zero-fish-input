package dev.zeroinput.languagepack

import java.io.Reader
import org.junit.Assert.*
import org.junit.Test

class LanguagePackDictionaryJsonTest {
    @Test fun dictionaryShapesKeepRowsAndExplicitRecordsOverrideTheirOtherFields() {
        val json = """[
          {"ni":["你", "妮"]},
          {"wrapped":[{"shortcut":"hao","value":"好"}]},
          ["zhong","中"], ["国","guo"],
          {"record":{"extra":"ignored","value":"是","shortcut":"shi"}}
        ]"""
        assertEquals(setOf("ni" to "你", "ni" to "妮", "hao" to "好", "zhong" to "中", "guo" to "国", "shi" to "是"),
            read(json).map { it.shortcut to it.value }.toSet())
    }

    @Test fun repeatedRecordsAreFoldedWithoutRetainingTheDocumentOrDuplicateObjects() {
        val row = """{"shortcut":"ni","value":"public"}"""
        // Generates the former 14 MB OOM input without allocating it in the test.
        val reader = object : Reader() {
            private var position = -1
            private val body = "$row,"
            private val end = body.length * 400_000
            override fun read(): Int {
                position++
                return when {
                    position == 0 -> '['.code
                    position == end -> ']'.code
                    position > end -> -1
                    else -> body[(position - 1) % body.length].code
                }
            }
            override fun read(target: CharArray, offset: Int, length: Int): Int {
                if (length == 0) return 0
                var count = 0
                while (count < length) { val value = read(); if (value < 0) break; target[offset + count++] = value.toChar() }
                return if (count == 0) -1 else count
            }
            override fun close() = Unit
        }
        assertEquals(setOf(PackDictionaryEntry("ni", "public")), LanguagePackDictionaryJson.read(reader, 50_000))
    }

    @Test fun invalidTailAndDuplicateKeysStillFailAfterTheOutputBudget() {
        for (json in listOf("""[{"ni":"你"}, {"bad":true}] {}""",
            """[{"ni":"你"}, {"key":1,"\u006bey":2}]""", """[{"ni":"你"}, [1,]]""",
            """{"ni":"\u１２３４"}""")) {
            assertThrows(IllegalArgumentException::class.java) { read(json, limit = 0) }
        }
    }

    @Test fun oversizedDictionaryValuesAreSkippedWithoutDroppingValidRows() {
        val large = "a".repeat(100_000)
        val json = """[{"shortcut":"bad","value":"$large"},{"ni":"你"},["$large","bad"],{"hao":"好"}]"""
        assertEquals(setOf("ni" to "你", "hao" to "好"), read(json).map { it.shortcut to it.value }.toSet())
        assertThrows(IllegalArgumentException::class.java) { read("""[{"bad":"$large\q"},{"ni":"你"}]""") }
        assertThrows(IllegalArgumentException::class.java) { read("""[{"bad":"$large"}, [1,]]""") }
        assertThrows(IllegalArgumentException::class.java) { read("{\"$large\":0}") }
        assertEquals(setOf(PackDictionaryEntry("ni", "你")), read("""[{"bad":1${"0".repeat(5000)}},{"ni":"你"}]"""))
        assertThrows(IllegalArgumentException::class.java) { read("""[{"bad":1${"0".repeat(5000)}e},{"ni":"你"}]""") }
    }

    @Test fun objectKeyBudgetsFailBeforeLargeTreesCanBeAllocated() {
        val keys = (0..50_000).joinToString(",") { "\"key$it\":0" }
        assertThrows(IllegalArgumentException::class.java) { read("{$keys}") }
    }

    @Test fun invalidSurrogatesFailEvenInKeysSkippedValuesAndAfterTheEntryLimit() {
        for (bad in listOf("\\uD800", "\\uDC00", "\\uDC00\\uD800", "\\uD800a", "\\uD800\\uD800")) {
            for (json in listOf("""{"$bad":"word"}""", """{"a":"$bad"}""",
                """[{"a":"ok"},{"b":"${"a".repeat(5000)}$bad"}]""")) {
                assertThrows(IllegalArgumentException::class.java) { read(json, limit = 1) }
            }
        }
        assertEquals("𠀀👩‍💻", read("""{"a":"\uD840\uDC00👩‍💻"}""").single().value)
        assertNull(PackDictionaryEntry.create("a", "\uD800"))
    }

    @Test fun onlyFullyTypeableShortcutsReachThePrefixIndex() {
        assertTrue(read("""[{"shortcut":"a.b","value":"丙"}]""").isEmpty())
        val valid = listOf("a-b", "a_b", "a'b", "a".repeat(64))
        valid.forEach { assertNotNull(PackDictionaryEntry.create(it, "ok")) }
        assertNull(PackDictionaryEntry.create("a".repeat(65), "ok"))
    }

    @Test fun nonStartingCodesAreSkippedBeforeTheEntryBudgetAndCannotReverseAnEnglishValue() {
        for (invalid in listOf("9", "9b", "-b", "_b", "'b", "-", "_", "'", "９a", "éx")) {
            val document = """[
                {"shortcut":"$invalid","value":"丁"},
                {"$invalid":["丁"]},
                ["$invalid","word"],
                [" $invalid ","word"],
                {"A9b":"甲"}
            ]"""
            assertEquals(setOf(PackDictionaryEntry("a9b", "甲")), read(document, limit = 1))
        }
        assertEquals(setOf(PackDictionaryEntry("guo", "国")), read("""[["国","guo"]]"""))
    }

    @Test fun aBadFirstColumnDoesNotMakeAnEnglishValueTheShortcut() {
        for (bad in listOf("9.b", "+b", "a.b", "9".repeat(65), "a".repeat(65), "9é", "😀")) {
            val json = """[["$bad","word"],{"$bad":"word"},{"ok":"kept"}]"""
            assertEquals(setOf(PackDictionaryEntry("ok", "kept")), read(json, limit = 1))
        }
    }

    @Test fun hanTextIdentifiesReverseRowsEvenWhenMixedWithLettersNumbersOrSymbols() {
        val rows = """[["国","guo"],{"A股":"AGU"},["第9章","di9zhang"],["𠀀!","ext"],
            ["国","9.b"],["A股","a９b"],["ok","😀"],["abc","word"]]"""
        assertEquals(setOf("guo" to "国", "agu" to "A股", "di9zhang" to "第9章", "ext" to "𠀀!",
            "ok" to "😀", "abc" to "word"), read(rows).map { it.shortcut to it.value }.toSet())
    }

    @Test fun nonAsciiDigitsNeverUseTheEntryBudgetOrChangeValues() {
        for (digit in listOf("９", "١", "१")) {
            val bad = "a${digit}b"
            val rows = """[{"shortcut":"$bad","value":"word"},{"$bad":["word"]},
                ["$bad","word"],{"$bad":"word"},{"a9b":"$digit"}]"""
            assertEquals(setOf(PackDictionaryEntry("a9b", digit)), read(rows, limit = 1))
        }
    }

    @Test fun onlyStringsCanSupplyPairFieldsCandidateTextAndRecordFields() {
        for (invalid in listOf("null", "true", "false", "100", """{"bad":"no"}""", """["国","9.b"]""")) {
            for (json in listOf(
                """[[$invalid,"word","extra"]]""",
                """[["ab",$invalid,"extra"]]""",
                """{"shortcut":$invalid,"value":"word","extra":"ignored"}""",
                """{"shortcut":"ab","value":$invalid,"extra":"ignored"}""",
            )) assertTrue(read(json).isEmpty())
        }
        assertTrue(read("""{"ab":[null,100,true,false,["bad"]]}""").isEmpty())
    }

    @Test fun skippedFieldsDoNotShiftPairsOrConsumeSlotsAndNestedEntriesSurvive() {
        val rows = """[
            [null,"word"], ["ab",{"bad":"no"}], ["ab",null,"shifted"],
            {"ab":[null,["wrong"],false,100,"null","100","true"]},
            ["null","word"], {"wrapper":[{"shortcut":"guo","value":"国"}]},
            {"record":{"shortcut":"abc","value":"nested"}}
        ]"""
        assertEquals(setOf(PackDictionaryEntry("ab", "null")), read(rows, limit = 1))
        assertEquals(setOf("ab" to "null", "ab" to "100", "ab" to "true", "null" to "word",
            "guo" to "国", "abc" to "nested"), read(rows).map { it.shortcut to it.value }.toSet())
    }

    @Test fun earlierRowsAreExcludedBeforeLimitingEveryJsonShape() {
        val previous = setOf(PackDictionaryEntry("guo", "国"))
        for (rows in listOf(
            """[["国"," GUO "],["guo","果"],["z","late"]]""",
            """{"GUO":["国","果","late"]}""",
            """{"group":[{"shortcut":"guo","value":"国"},{"shortcut":"guo","value":"果"}]}""",
            """{"GUO":"国","guo":"果","z":"late"}""",
        )) {
            assertEquals(setOf(PackDictionaryEntry("guo", "果")),
                LanguagePackDictionaryJson.read(rows.reader(), 2, previous))
        }
        assertEquals(setOf(PackDictionaryEntry("guo", "国")), previous)
    }

    private fun read(json: String, limit: Int = 50_000) = LanguagePackDictionaryJson.read(json.reader(), limit)
}
