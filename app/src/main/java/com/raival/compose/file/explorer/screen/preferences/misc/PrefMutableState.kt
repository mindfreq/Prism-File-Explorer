package com.raival.compose.file.explorer.screen.preferences.misc

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.raival.compose.file.explorer.App
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * One blocking DataStore read for the whole process instead of one per
 * preference delegate (36 runBlocking reads before the first frame) and
 * one per folder open for per-folder configs. The snapshot holds every
 * key, including per-folder sorting/view configs. Writes during the
 * session update in-memory state/caches immediately and persist async,
 * so the snapshot is only ever the initial state.
 */
object PreferencesSnapshot {
    val preferences: Preferences by lazy {
        runBlocking { App.globalClass.prefDataStore.data.first() }
    }

    operator fun <A> get(key: Preferences.Key<A>): A? = preferences[key]
}

// Single-threaded so rapid toggles persist in the order they happened.
private val prefWriteScope =
    CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

fun editPreferencesAsync(
    onFailure: () -> Unit = {},
    transform: (MutablePreferences) -> Unit
) {
    prefWriteScope.launch {
        try {
            App.globalClass.prefDataStore.edit(transform)
        } catch (_: Exception) {
            onFailure()
        }
    }
}

inline fun <reified A> prefMutableState(
    keyName: String,
    defaultValue: A,
    getPreferencesKey: (keyName: String) -> Preferences.Key<A>,
): MutableState<A> {
    val key: Preferences.Key<A> = getPreferencesKey(keyName)
    val snapshotMutableState: MutableState<A> = mutableStateOf(
        PreferencesSnapshot[key] ?: defaultValue
    )

    return object : MutableState<A> {
        override var value: A
            get() = snapshotMutableState.value
            set(value) {
                val rollbackValue = snapshotMutableState.value
                // Optimistic state update; persistence must not block the UI
                // thread on every settings toggle.
                snapshotMutableState.value = value
                editPreferencesAsync(
                    onFailure = {
                        if (snapshotMutableState.value == value) {
                            snapshotMutableState.value = rollbackValue
                        }
                    }
                ) {
                    if (value != null) {
                        it[key] = value as A
                    } else {
                        it.remove(key)
                    }
                }
            }

        override fun component1() = value
        override fun component2(): (A) -> Unit = { value = it }
    }
}
