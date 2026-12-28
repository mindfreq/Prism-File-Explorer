package com.raival.compose.file.explorer.screen.preferences.misc

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import com.raival.compose.file.explorer.App.Companion.globalClass
import com.raival.compose.file.explorer.App.Companion.logger
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.IOException

val Context.prefDataStore: DataStore<Preferences> by preferencesDataStore(name = "preferences")

data class PreferenceItem(
    val key: String,
    val value: String,
    val type: String
)

/**
 * Serialises the current preferences for export.
 *
 * Only known, valid preferences are exported (see
 * [PreferencesImportValidator]): obsolete keys from older versions and any
 * corrupted stored values are dropped instead of being propagated into an
 * export file that would later fail validation. Entries are sorted by key
 * so exports are deterministic.
 */
suspend fun exportPreferences(): String {
    val preferences = globalClass.prefDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }.first()

    val exportData = preferences.asMap().mapNotNull { (key, value) ->
        val item = PreferenceItem(
            key = key.name,
            value = when (value) {
                is Set<*> -> Gson().toJson(value.filterIsInstance<String>().sorted())
                else -> value.toString()
            },
            type = when (value) {
                is String -> "string"
                is Int -> "int"
                is Boolean -> "boolean"
                is Float -> "float"
                is Long -> "long"
                is Set<*> -> "stringSet"
                else -> "string"
            }
        )
        try {
            // Keep only items that would pass import validation.
            PreferencesImportValidator.validateItem(item.key, item.value, item.type)
                ?.let { item }
        } catch (e: PreferencesImportValidator.InvalidPreferencesException) {
            logger.logWarning("Skipping invalid preference on export: ${item.key}")
            null
        }
    }.sortedBy { it.key }

    return Gson().toJson(exportData)
}

/**
 * Imports preferences from a file, reading at most
 * [PreferencesImportValidator.MAX_IMPORT_BYTES] so a huge or malicious
 * file cannot exhaust memory before validation runs.
 */
suspend fun importPreferences(file: File): PreferencesImportValidator.Result {
    if (!file.isFile) {
        throw PreferencesImportValidator.InvalidPreferencesException(
            "Preferences file does not exist"
        )
    }
    if (file.length() > PreferencesImportValidator.MAX_IMPORT_BYTES) {
        throw PreferencesImportValidator.InvalidPreferencesException(
            "Preferences file is too large"
        )
    }
    val bytes = file.inputStream().use { input ->
        val buffer = ByteArray(PreferencesImportValidator.MAX_IMPORT_BYTES + 1)
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read < 0) break
            total += read
        }
        if (total > PreferencesImportValidator.MAX_IMPORT_BYTES) {
            throw PreferencesImportValidator.InvalidPreferencesException(
                "Preferences file is too large"
            )
        }
        buffer.copyOf(total)
    }
    return importPreferences(String(bytes, Charsets.UTF_8))
}

/**
 * Validates and applies imported preferences.
 *
 * Validation happens fully before anything is written, and the write is a
 * single DataStore edit, so an invalid file changes nothing. Imported
 * values are merged over the current preferences instead of clearing them
 * first: importing a partial or older export can no longer wipe settings
 * that are not present in the file. Unknown keys are skipped and reported
 * in the result.
 */
suspend fun importPreferences(jsonData: String): PreferencesImportValidator.Result {
    val result = PreferencesImportValidator.validate(jsonData)

    globalClass.prefDataStore.edit { preferences ->
        result.preferences.forEach { preference ->
            when (preference.type) {
                "string" -> preferences[stringPreferencesKey(preference.key)] =
                    preference.value as String

                "int" -> preferences[intPreferencesKey(preference.key)] =
                    preference.value as Int

                "boolean" -> preferences[booleanPreferencesKey(preference.key)] =
                    preference.value as Boolean

                "stringSet" -> {
                    @Suppress("UNCHECKED_CAST")
                    preferences[stringSetPreferencesKey(preference.key)] =
                        preference.value as Set<String>
                }
            }
        }
    }

    if (result.skippedUnknownKeys.isNotEmpty()) {
        logger.logWarning(
            "Skipped unknown preference keys on import: " +
                result.skippedUnknownKeys.joinToString()
        )
    }
    return result
}
