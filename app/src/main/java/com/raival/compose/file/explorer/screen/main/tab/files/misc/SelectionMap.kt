package com.raival.compose.file.explorer.screen.main.tab.files.misc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Insertion-ordered map whose reads subscribe the caller to a version
 * counter bumped on every mutation. Selection used to be a plain
 * LinkedHashMap, so Compose could not observe it and the whole file list
 * was force-reloaded (clear + addAll) on every selection change.
 * mutableStateMapOf would lose selection order, which batch operations
 * (rename, share) rely on, hence this wrapper.
 */
class SelectionMap<K, V> : LinkedHashMap<K, V>() {
    private var version by mutableIntStateOf(0)

    private fun touch() {
        version++
    }

    override val size: Int
        get() {
            version
            return super.size
        }

    override fun isEmpty(): Boolean {
        version
        return super.isEmpty()
    }

    override fun containsKey(key: K): Boolean {
        version
        return super.containsKey(key)
    }

    override fun containsValue(value: V): Boolean {
        version
        return super.containsValue(value)
    }

    override fun get(key: K): V? {
        version
        return super.get(key)
    }

    override val keys: MutableSet<K>
        get() {
            version
            return super.keys
        }

    override val values: MutableCollection<V>
        get() {
            version
            return super.values
        }

    override val entries: MutableSet<MutableMap.MutableEntry<K, V>>
        get() {
            version
            return super.entries
        }

    override fun put(key: K, value: V): V? {
        val previous = super.put(key, value)
        touch()
        return previous
    }

    override fun putAll(from: Map<out K, V>) {
        if (from.isEmpty()) return
        super.putAll(from)
        touch()
    }

    override fun remove(key: K): V? {
        val previous = super.remove(key)
        if (previous != null) touch()
        return previous
    }

    override fun clear() {
        if (super.isEmpty()) return
        super.clear()
        touch()
    }
}
