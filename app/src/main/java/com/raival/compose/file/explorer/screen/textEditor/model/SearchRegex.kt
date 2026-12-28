package com.raival.compose.file.explorer.screen.textEditor.model

import java.util.regex.PatternSyntaxException

/**
 * Pure validation for user-typed search / batch-rename patterns.
 *
 * The Sora editor's EditorSearcher compiles the query as a Java regex and
 * throws PatternSyntaxException for an unfinished pattern such as "(" or
 * "[a-". Typing such a pattern character by character used to crash the
 * viewer/editor (and batch-rename preview, which compiles the find pattern
 * the same way). Callers must check [isValidPattern] before handing a
 * pattern to the editor or to String.replace(Regex, ...).
 */
object SearchRegex {

    /** Compiles [pattern] the same way the editor does; null when invalid. */
    fun compileOrNull(pattern: String): Regex? = try {
        Regex(pattern)
    } catch (_: PatternSyntaxException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    fun isValidPattern(pattern: String): Boolean = compileOrNull(pattern) != null

    /**
     * Whether [query] may be passed to the editor searcher right now.
     * Plain-text queries are always safe; regex queries must compile.
     */
    fun canSearch(query: String, useRegex: Boolean): Boolean =
        query.isNotEmpty() && (!useRegex || isValidPattern(query))
}
