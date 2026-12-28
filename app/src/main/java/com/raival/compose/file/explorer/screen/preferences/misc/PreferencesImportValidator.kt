package com.raival.compose.file.explorer.screen.preferences.misc

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

/**
 * Strict validation for imported preference files (`.prismPrefs`).
 *
 * The export format is a JSON array of `{"key", "value", "type"}` objects
 * where every value is encoded as a string. Historically the importer
 * trusted this file completely: it cleared all preferences and wrote
 * whatever keys/types/values the file contained, so a crafted file could
 * store a value of the wrong type under a known key (crashing every later
 * read), an out-of-range enum ordinal, an invalid date pattern, a huge
 * string set, or malformed nested JSON.
 *
 * This validator is the gatekeeper:
 * - The whole file is size-limited and must be strict JSON (no trailing
 *   garbage, no lenient syntax).
 * - Only known preference keys are accepted, each with its exact expected
 *   type and a checked value range / nested schema. A known key with a
 *   bad type or value rejects the entire import, so nothing is applied
 *   partially.
 * - Unknown keys (from newer/older app versions) are skipped and
 *   reported, never written.
 * - Duplicate keys reject the entire import as ambiguous.
 *
 * Pure JVM + Gson, so it can be unit tested without Android. The key
 * allowlist mirrors `PreferencesManager`; when a preference is added or
 * removed there, update this file in the same change.
 */
object PreferencesImportValidator {

    const val MAX_IMPORT_BYTES = 2 * 1024 * 1024
    const val MAX_ITEMS = 4096
    const val MAX_STRING_VALUE_CHARS = 256 * 1024
    const val MAX_SET_ENTRIES = 1000
    const val MAX_PATH_CHARS = 4096

    class InvalidPreferencesException(message: String) : IllegalArgumentException(message)

    /** A validated preference, ready to write to DataStore. */
    data class ValidatedPreference(
        val key: String,
        val type: String,
        /** String, Int, Boolean, or Set<String>, matching [type]. */
        val value: Any
    )

    data class Result(
        val preferences: List<ValidatedPreference>,
        val skippedUnknownKeys: List<String>
    )

    private val BOOLEAN_KEYS = setOf(
        "showBottomBarLabels",
        "hideToolbar",
        "showFolderContentCount",
        "showHiddenFiles",
        "showFileOptionMenuOnLongClick",
        "disablePullDownToRefresh",
        "skipHomeWhenTabClosed",
        "closeTabOnBackPress",
        "confirmBeforeAppClose",
        "rememberLastSession",
        "useBuiltInViewer",
        "removeHiddenPathsFromRecentFiles",
        "moveToRecycleBin",
        "pinLineNumber",
        "symbolPairAutoCompletion",
        "autoIndent",
        "enableMagnifier",
        "useICULibToSelectWords",
        "deleteEmptyLineFast",
        "deleteMultiSpaces",
        "readOnly",
        "wordWrap",
        "showFoldersFirst",
        "reverseFilesSortingMethod"
    )

    /** Int keys with their inclusive valid range. */
    private val INT_KEYS: Map<String, IntRange> = mapOf(
        // ThemePreference ordinals: LIGHT, DARK, SYSTEM
        "theme" to 0..2,
        // FileItemSize ordinals: EXTRA_SMALL .. EXTRA_LARGE
        "fileListSize" to 0..4,
        // SortingMethod: SORT_BY_NAME .. SORT_BY_TYPE
        "filesSortingMethod" to 1..4,
        // -1 means unlimited; the UI offers 5/10/15/25.
        "textEditorRecentFilesLimit" to -1..1000
    )

    private val STRING_SET_KEYS = setOf(
        "bookmarks",
        "pinnedFiles",
        "excludedPathFromRecentFiles"
    )

    private val DYNAMIC_STRING_KEY_PREFIXES = listOf(
        "viewConfigPrefs_",
        "fileSortingPrefs_"
    )

    /**
     * Validates [jsonData] and returns the preferences that may be
     * written. Throws [InvalidPreferencesException] if the file is not a
     * safe, well-formed preferences export.
     */
    fun validate(jsonData: String): Result {
        if (jsonData.toByteArray(Charsets.UTF_8).size > MAX_IMPORT_BYTES) {
            throw InvalidPreferencesException("Preferences file is too large")
        }
        val root = parseStrictJson(jsonData)
        if (!root.isJsonArray) {
            throw InvalidPreferencesException("Preferences file must contain a JSON array")
        }
        val items = root.asJsonArray
        if (items.size() > MAX_ITEMS) {
            throw InvalidPreferencesException("Preferences file contains too many entries")
        }

        val validated = mutableListOf<ValidatedPreference>()
        val skippedUnknownKeys = mutableListOf<String>()
        val seenKeys = mutableSetOf<String>()

        for (item in items) {
            if (!item.isJsonObject) {
                throw InvalidPreferencesException("Each preference must be a JSON object")
            }
            val obj = item.asJsonObject
            val key = requiredStringField(obj, "key")
            val value = requiredStringField(obj, "value")
            val type = requiredStringField(obj, "type")
            if (key.isEmpty() || key.length > MAX_PATH_CHARS || key.contains('\u0000')) {
                throw InvalidPreferencesException("Invalid preference key")
            }
            if (!seenKeys.add(key)) {
                throw InvalidPreferencesException("Duplicate preference key: $key")
            }
            if (value.length > MAX_STRING_VALUE_CHARS) {
                throw InvalidPreferencesException("Value for $key is too large")
            }

            val preference = validateItem(key, value, type)
            if (preference == null) {
                skippedUnknownKeys.add(key)
            } else {
                validated.add(preference)
            }
        }

        return Result(validated, skippedUnknownKeys)
    }

    /**
     * Validates a single exported item. Returns null for an unknown key
     * (skip it), throws for a known key with a bad type/value. Used both
     * by [validate] and to filter exports so a corrupted or obsolete
     * stored value is never written into an export file.
     */
    fun validateItem(key: String, value: String, type: String): ValidatedPreference? {
        return when {
            key in BOOLEAN_KEYS -> {
                requireType(key, type, "boolean")
                when (value) {
                    "true" -> ValidatedPreference(key, type, true)
                    "false" -> ValidatedPreference(key, type, false)
                    else -> throw InvalidPreferencesException(
                        "Value for $key must be true or false"
                    )
                }
            }

            key in INT_KEYS -> {
                requireType(key, type, "int")
                val parsed = value.toIntOrNull()
                    ?: throw InvalidPreferencesException("Value for $key must be an integer")
                val range = INT_KEYS.getValue(key)
                if (parsed !in range || (key == "textEditorRecentFilesLimit" && parsed == 0)) {
                    throw InvalidPreferencesException("Value for $key is out of range")
                }
                ValidatedPreference(key, type, parsed)
            }

            key in STRING_SET_KEYS -> {
                requireType(key, type, "stringSet")
                ValidatedPreference(key, type, parsePathSet(key, value))
            }

            key == "dateTimeFormat" -> {
                requireType(key, type, "string")
                validateDateTimeFormat(value)
                ValidatedPreference(key, type, value)
            }

            key == "homeTabLayout" -> {
                requireType(key, type, "string")
                validateHomeTabLayout(value)
                ValidatedPreference(key, type, value)
            }

            key == "startupTabs" || key == "lastSessionTabs" -> {
                requireType(key, type, "string")
                validateStartupTabs(value)
                ValidatedPreference(key, type, value)
            }

            key == "defaultOpeningMethods" -> {
                requireType(key, type, "string")
                validateDefaultOpeningMethods(value)
                ValidatedPreference(key, type, value)
            }

            key == "viewConfigPrefs" -> {
                requireType(key, type, "string")
                validateViewConfigPrefs(value)
                ValidatedPreference(key, type, value)
            }

            DYNAMIC_STRING_KEY_PREFIXES.any { key.startsWith(it) } -> {
                val path = key.substringAfter('_')
                if (path.isEmpty() || path.contains('\u0000')) {
                    throw InvalidPreferencesException("Invalid preference key: $key")
                }
                requireType(key, type, "string")
                if (key.startsWith("viewConfigPrefs_")) {
                    validateViewConfigPrefs(value)
                } else {
                    validateFileSortingPrefs(value)
                }
                ValidatedPreference(key, type, value)
            }

            else -> null
        }
    }

    // ------------------------------------------------------------------
    // Nested schema validation. These values are JSON documents stored as
    // preference strings and later parsed with Gson into data classes.
    // Gson bypasses constructors, so missing/wrongly-typed fields would
    // otherwise surface as nulls and crashes far from the import.
    // ------------------------------------------------------------------

    private fun validateDateTimeFormat(value: String) {
        if (value.isEmpty() || value.length > 64) {
            throw InvalidPreferencesException("Invalid date/time format")
        }
        try {
            SimpleDateFormat(value, Locale.US)
        } catch (_: IllegalArgumentException) {
            throw InvalidPreferencesException("Invalid date/time format")
        }
    }

    private fun validateHomeTabLayout(value: String) {
        val root = parseStrictJsonObject(value, "homeTabLayout")
        val sections = requiredArrayField(root, "sections", "homeTabLayout")
        if (sections.size() !in 1..32) {
            throw InvalidPreferencesException("homeTabLayout has an invalid section count")
        }
        val idToType = mapOf(
            "recent_files" to "RECENT_FILES",
            "categories" to "CATEGORIES",
            "storage" to "STORAGE",
            "bookmarks" to "BOOKMARKS",
            "pinned_files" to "PINNED_FILES",
            "recycle_bin" to "RECYCLE_BIN",
            "jump_to_path" to "JUMP_TO_PATH"
        )
        val seenIds = mutableSetOf<String>()
        for (section in sections) {
            val obj = asObject(section, "homeTabLayout section")
            val id = requiredStringField(obj, "id")
            val type = requiredStringField(obj, "type")
            if (idToType[id] != type) {
                throw InvalidPreferencesException("homeTabLayout has an unknown section")
            }
            if (!seenIds.add(id)) {
                throw InvalidPreferencesException("homeTabLayout has duplicate sections")
            }
            val title = requiredStringField(obj, "title")
            if (title.length > 128) {
                throw InvalidPreferencesException("homeTabLayout title is too long")
            }
            requiredBooleanField(obj, "isEnabled")
            val order = requiredIntField(obj, "order")
            if (order !in 0..100) {
                throw InvalidPreferencesException("homeTabLayout order is out of range")
            }
        }
    }

    private fun validateStartupTabs(value: String) {
        val root = parseStrictJsonObject(value, "startupTabs")
        val tabs = requiredArrayField(root, "tabs", "startupTabs")
        if (tabs.size() > 64) {
            throw InvalidPreferencesException("startupTabs has too many tabs")
        }
        for (tab in tabs) {
            val obj = asObject(tab, "startup tab")
            val type = requiredStringField(obj, "type")
            if (type !in setOf("HOME", "APPS", "FILES")) {
                throw InvalidPreferencesException("Unknown startup tab type")
            }
            val extra = optionalStringField(obj, "extra") ?: ""
            if (extra.length > MAX_PATH_CHARS || extra.contains('\u0000')) {
                throw InvalidPreferencesException("Invalid startup tab path")
            }
            optionalStringField(obj, "id")?.let { id ->
                try {
                    UUID.fromString(id)
                } catch (_: IllegalArgumentException) {
                    throw InvalidPreferencesException("Invalid startup tab id")
                }
            }
        }
    }

    private fun validateDefaultOpeningMethods(value: String) {
        val root = parseStrictJsonObject(value, "defaultOpeningMethods")
        val methods = requiredArrayField(root, "openingMethods", "defaultOpeningMethods")
        if (methods.size() > 256) {
            throw InvalidPreferencesException("defaultOpeningMethods has too many entries")
        }
        val extensionPattern = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,15}$")
        val packagePattern = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
        val classPattern =
            Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)*(\\\$[a-zA-Z0-9_]+)*$")
        val seenExtensions = mutableSetOf<String>()
        for (method in methods) {
            val obj = asObject(method, "opening method")
            val extension = requiredStringField(obj, "extension")
            val packageName = requiredStringField(obj, "packageName")
            val className = requiredStringField(obj, "className")
            if (!extensionPattern.matches(extension) ||
                packageName.length > 255 || !packagePattern.matches(packageName) ||
                className.length > 512 || !classPattern.matches(className)
            ) {
                throw InvalidPreferencesException("Invalid default opening method")
            }
            if (!seenExtensions.add(extension.lowercase(Locale.US))) {
                throw InvalidPreferencesException("Duplicate default opening method")
            }
        }
    }

    private fun validateViewConfigPrefs(value: String) {
        val root = parseStrictJsonObject(value, "viewConfigPrefs")
        val viewType = requiredStringField(root, "viewType")
        if (viewType !in setOf("LIST", "GRID")) {
            throw InvalidPreferencesException("Invalid view type")
        }
        val columnCount = requiredIntField(root, "columnCount")
        if (columnCount !in 1..8) {
            throw InvalidPreferencesException("Column count is out of range")
        }
        requiredBooleanField(root, "cropThumbnails")
        requiredBooleanField(root, "galleryMode")
        requiredBooleanField(root, "hideMediaNames")
        val itemSize = requiredIntField(root, "itemSize")
        if (itemSize !in 0..4) {
            throw InvalidPreferencesException("Item size is out of range")
        }
    }

    private fun validateFileSortingPrefs(value: String) {
        val root = parseStrictJsonObject(value, "fileSortingPrefs")
        val sortMethod = requiredIntField(root, "sortMethod")
        if (sortMethod !in 1..4) {
            throw InvalidPreferencesException("Sort method is out of range")
        }
        requiredBooleanField(root, "showFoldersFirst")
        requiredBooleanField(root, "reverseSorting")
        requiredBooleanField(root, "applyForThisFileOnly")
    }

    private fun parsePathSet(key: String, value: String): Set<String> {
        val root = parseStrictJson(value)
        if (!root.isJsonArray) {
            throw InvalidPreferencesException("Value for $key must be a JSON array")
        }
        val array = root.asJsonArray
        if (array.size() > MAX_SET_ENTRIES) {
            throw InvalidPreferencesException("Value for $key has too many entries")
        }
        val result = mutableSetOf<String>()
        for (entry in array) {
            if (!entry.isJsonPrimitive || !entry.asJsonPrimitive.isString) {
                throw InvalidPreferencesException("Value for $key must contain only strings")
            }
            val path = entry.asString
            if (path.isEmpty() || path.length > MAX_PATH_CHARS || path.contains('\u0000')) {
                throw InvalidPreferencesException("Value for $key contains an invalid path")
            }
            result.add(path)
        }
        return result
    }

    // ------------------------------------------------------------------
    // Strict JSON helpers
    // ------------------------------------------------------------------

    private fun parseStrictJson(json: String): JsonElement {
        val reader = JsonReader(StringReader(json))
        reader.isLenient = false
        val element = try {
            JsonParser.parseReader(reader)
        } catch (e: Exception) {
            throw InvalidPreferencesException("Malformed JSON: ${e.message}")
        }
        try {
            // Reject trailing content after the top-level value.
            if (reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                throw InvalidPreferencesException("Trailing content after JSON value")
            }
        } catch (e: InvalidPreferencesException) {
            throw e
        } catch (e: Exception) {
            throw InvalidPreferencesException("Malformed JSON: ${e.message}")
        }
        return element ?: throw InvalidPreferencesException("Empty JSON value")
    }

    private fun parseStrictJsonObject(json: String, name: String): JsonObject {
        val element = parseStrictJson(json)
        if (!element.isJsonObject) {
            throw InvalidPreferencesException("$name must be a JSON object")
        }
        return element.asJsonObject
    }

    private fun asObject(element: JsonElement, name: String): JsonObject {
        if (!element.isJsonObject) {
            throw InvalidPreferencesException("$name must be a JSON object")
        }
        return element.asJsonObject
    }

    private fun requiredStringField(obj: JsonObject, field: String): String {
        val element = obj.get(field)
            ?: throw InvalidPreferencesException("Missing field: $field")
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) {
            throw InvalidPreferencesException("Field $field must be a string")
        }
        return element.asString
    }

    private fun optionalStringField(obj: JsonObject, field: String): String? {
        val element = obj.get(field) ?: return null
        if (element.isJsonNull) return null
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isString) {
            throw InvalidPreferencesException("Field $field must be a string")
        }
        return element.asString
    }

    private fun requiredBooleanField(obj: JsonObject, field: String): Boolean {
        val element = obj.get(field)
            ?: throw InvalidPreferencesException("Missing field: $field")
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isBoolean) {
            throw InvalidPreferencesException("Field $field must be a boolean")
        }
        return element.asBoolean
    }

    private fun requiredIntField(obj: JsonObject, field: String): Int {
        val element = obj.get(field)
            ?: throw InvalidPreferencesException("Missing field: $field")
        if (!element.isJsonPrimitive || !element.asJsonPrimitive.isNumber) {
            throw InvalidPreferencesException("Field $field must be a number")
        }
        // Reject non-integral numbers such as 1.5 or 1e10.
        val raw = element.asJsonPrimitive.toString()
        return raw.toIntOrNull()
            ?: throw InvalidPreferencesException("Field $field must be an integer")
    }

    private fun requiredArrayField(obj: JsonObject, field: String, name: String): JsonArray {
        val element = obj.get(field)
            ?: throw InvalidPreferencesException("$name is missing field: $field")
        if (!element.isJsonArray) {
            throw InvalidPreferencesException("$name field $field must be an array")
        }
        return element.asJsonArray
    }

    private fun requireType(key: String, actualType: String, expectedType: String) {
        if (actualType != expectedType) {
            throw InvalidPreferencesException(
                "Preference $key must have type $expectedType"
            )
        }
    }
}
