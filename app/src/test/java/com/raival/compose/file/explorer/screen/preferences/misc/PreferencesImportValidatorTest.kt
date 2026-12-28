package com.raival.compose.file.explorer.screen.preferences.misc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PreferencesImportValidatorTest {

    private fun item(key: String, value: String, type: String): String =
        """{"key":"$key","value":${jsonString(value)},"type":"$type"}"""

    private fun jsonString(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n") + "\""

    private fun assertInvalid(json: String) {
        try {
            PreferencesImportValidator.validate(json)
            fail("Expected InvalidPreferencesException for: $json")
        } catch (_: PreferencesImportValidator.InvalidPreferencesException) {
            // Expected.
        }
    }

    @Test
    fun acceptsValidExport() {
        val json = "[" + listOf(
            item("theme", "2", "int"),
            item("showHiddenFiles", "true", "boolean"),
            item("moveToRecycleBin", "false", "boolean"),
            item("fileListSize", "4", "int"),
            item("filesSortingMethod", "1", "int"),
            item("textEditorRecentFilesLimit", "-1", "int"),
            item("dateTimeFormat", "yyyy-MM-dd HH:mm:ss", "string"),
            item("bookmarks", """["/storage/emulated/0/Download"]""", "stringSet"),
            item(
                "homeTabLayout",
                """{"sections":[{"id":"storage","type":"STORAGE","title":"Storage","isEnabled":true,"order":2}]}""",
                "string"
            ),
            item(
                "startupTabs",
                """{"tabs":[{"type":"HOME","extra":"","id":"123e4567-e89b-12d3-a456-426614174000"}]}""",
                "string"
            ),
            item(
                "defaultOpeningMethods",
                """{"openingMethods":[{"extension":"txt","packageName":"com.example.editor","className":"com.example.editor.MainActivity"}]}""",
                "string"
            ),
            item(
                "viewConfigPrefs",
                """{"viewType":"GRID","columnCount":4,"cropThumbnails":true,"galleryMode":false,"hideMediaNames":false,"itemSize":2}""",
                "string"
            ),
            item(
                "viewConfigPrefs_/storage/emulated/0",
                """{"viewType":"LIST","columnCount":1,"cropThumbnails":false,"galleryMode":false,"hideMediaNames":true,"itemSize":2}""",
                "string"
            ),
            item(
                "fileSortingPrefs_/storage/emulated/0",
                """{"sortMethod":2,"showFoldersFirst":true,"reverseSorting":false,"applyForThisFileOnly":true}""",
                "string"
            )
        ).joinToString(",") + "]"

        val result = PreferencesImportValidator.validate(json)

        assertEquals(14, result.preferences.size)
        assertTrue(result.skippedUnknownKeys.isEmpty())
        val theme = result.preferences.first { it.key == "theme" }
        assertEquals(2, theme.value)
        val bookmarks = result.preferences.first { it.key == "bookmarks" }
        assertEquals(setOf("/storage/emulated/0/Download"), bookmarks.value)
    }

    @Test
    fun unknownKeysAreSkippedNotWritten() {
        val json = "[" + listOf(
            item("theme", "1", "int"),
            // Removed preference from an older version.
            item("signMergedApkBundleFiles", "true", "boolean"),
            item("someFuturePreference", "whatever", "string")
        ).joinToString(",") + "]"

        val result = PreferencesImportValidator.validate(json)

        assertEquals(1, result.preferences.size)
        assertEquals(
            listOf("signMergedApkBundleFiles", "someFuturePreference"),
            result.skippedUnknownKeys
        )
    }

    @Test
    fun wrongTypeForKnownKeyIsRejected() {
        // Storing a string under an int key would crash later reads.
        assertInvalid("[${item("theme", "dark", "string")}]")
        assertInvalid("[${item("showHiddenFiles", "1", "int")}]")
        assertInvalid("[${item("bookmarks", "[]", "string")}]")
        assertInvalid("[${item("theme", "1.5", "float")}]")
    }

    @Test
    fun outOfRangeValuesAreRejected() {
        assertInvalid("[${item("theme", "3", "int")}]")
        assertInvalid("[${item("theme", "-1", "int")}]")
        assertInvalid("[${item("fileListSize", "5", "int")}]")
        assertInvalid("[${item("filesSortingMethod", "0", "int")}]")
        assertInvalid("[${item("filesSortingMethod", "5", "int")}]")
        assertInvalid("[${item("textEditorRecentFilesLimit", "0", "int")}]")
        assertInvalid("[${item("textEditorRecentFilesLimit", "100000", "int")}]")
    }

    @Test
    fun nonBooleanValuesAreRejected() {
        assertInvalid("[${item("showHiddenFiles", "yes", "boolean")}]")
        assertInvalid("[${item("showHiddenFiles", "1", "boolean")}]")
        assertInvalid("[${item("showHiddenFiles", "", "boolean")}]")
    }

    @Test
    fun duplicateKeysAreRejected() {
        val json = "[${item("theme", "1", "int")},${item("theme", "2", "int")}]"
        assertInvalid(json)
    }

    @Test
    fun malformedJsonIsRejected() {
        assertInvalid("not json")
        assertInvalid("")
        assertInvalid("""{"key":"theme"}""")
        assertInvalid("[${item("theme", "1", "int")}] trailing")
        assertInvalid("[{'key':'theme'}]")
        assertInvalid("[123]")
        assertInvalid("""[{"key":"theme","value":"1"}]""")
        assertInvalid("""[{"key":"theme","value":1,"type":"int"}]""")
    }

    @Test
    fun oversizedFileIsRejected() {
        val huge = "[" + item("bookmarks", "x".repeat(3 * 1024 * 1024), "stringSet") + "]"
        assertInvalid(huge)
    }

    @Test
    fun invalidDateTimeFormatIsRejected() {
        assertInvalid("[${item("dateTimeFormat", "yyyy-MM-dd 'unterminated", "string")}]")
        assertInvalid("[${item("dateTimeFormat", "", "string")}]")
        assertInvalid("[${item("dateTimeFormat", "y".repeat(100), "string")}]")
    }

    @Test
    fun invalidNestedSchemasAreRejected() {
        // Unknown home section.
        assertInvalid(
            "[${item("homeTabLayout", """{"sections":[{"id":"evil","type":"STORAGE","title":"x","isEnabled":true,"order":0}]}""", "string")}]"
        )
        // Missing required field (Gson would produce a null).
        assertInvalid(
            "[${item("homeTabLayout", """{"sections":[{"id":"storage","type":"STORAGE","isEnabled":true,"order":0}]}""", "string")}]"
        )
        // Unknown startup tab type.
        assertInvalid(
            "[${item("startupTabs", """{"tabs":[{"type":"SHELL","extra":"rm -rf"}]}""", "string")}]"
        )
        // Malformed package name in a default opening method.
        assertInvalid(
            "[${item("defaultOpeningMethods", """{"openingMethods":[{"extension":"txt","packageName":"not a package","className":"Main"}]}""", "string")}]"
        )
        // Column count that would crash the grid.
        assertInvalid(
            "[${item("viewConfigPrefs", """{"viewType":"GRID","columnCount":100000,"cropThumbnails":false,"galleryMode":false,"hideMediaNames":false,"itemSize":2}""", "string")}]"
        )
        // Non-integral column count.
        assertInvalid(
            "[${item("viewConfigPrefs", """{"viewType":"GRID","columnCount":2.5,"cropThumbnails":false,"galleryMode":false,"hideMediaNames":false,"itemSize":2}""", "string")}]"
        )
        // Out-of-range sort method.
        assertInvalid(
            "[${item("fileSortingPrefs_/storage", """{"sortMethod":99,"showFoldersFirst":true,"reverseSorting":false,"applyForThisFileOnly":true}""", "string")}]"
        )
        // Nested value that is not JSON at all.
        assertInvalid("[${item("startupTabs", "hello", "string")}]")
    }

    @Test
    fun invalidStringSetsAreRejected() {
        assertInvalid("[${item("bookmarks", """[123]""", "stringSet")}]")
        assertInvalid("[${item("bookmarks", """{"a":1}""", "stringSet")}]")
        assertInvalid("[${item("bookmarks", """[""]""", "stringSet")}]")
        val tooMany = (1..1001).joinToString(",", "[", "]") { "\"/path/$it\"" }
        assertInvalid("[${item("bookmarks", tooMany, "stringSet")}]")
    }

    @Test
    fun emptyArrayIsAcceptedAsNoOp() {
        val result = PreferencesImportValidator.validate("[]")
        assertTrue(result.preferences.isEmpty())
    }
}
