package com.raival.compose.file.explorer.provider

/**
 * Pure (JVM-only) MIME-type filtering for the upload picker, shared by
 * [PrismDocumentsProvider] and the GET_CONTENT picker activity. Kept free of
 * Android types (no `MimeTypeMap`) so it can be unit tested on the host JVM;
 * the Android side only supplies the extension-to-MIME lookup.
 */

const val OCTET_STREAM_MIME_TYPE: String = "application/octet-stream"

/**
 * Lowercase extension of a file name without the dot, or null when there is
 * none. A leading dot does not count (`.gitignore` has no extension) and
 * neither does a trailing dot (`file.`).
 */
fun extensionOf(fileName: String): String? {
    val name = fileName.substringAfterLast('/')
    val lastDot = name.lastIndexOf('.')
    if (lastDot <= 0 || lastDot == name.lastIndex) return null
    return name.substring(lastDot + 1).lowercase()
}

/**
 * Normalizes a MIME type for comparison: lowercased, parameters stripped
 * (`text/plain; charset=utf-8` -> `text/plain`), a bare `*` becomes the
 * match-all wildcard. Returns null for blank or malformed values (anything
 * that is not `type/subtype` after normalization).
 */
fun normalizeMimeType(mimeType: String?): String? {
    val cleaned = mimeType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
    if (cleaned.isEmpty()) return null
    if (cleaned == "*") return "*/*"
    val slash = cleaned.indexOf('/')
    if (slash <= 0 || slash == cleaned.lastIndex) return null
    if (cleaned.indexOf('/', slash + 1) >= 0) return null
    return cleaned
}

/**
 * True if [candidateMimeType] satisfies a single [filter], where the filter
 * may be exact (`image/png`), a subtype wildcard (type + slash + star), or
 * the match-all wildcard. A malformed filter matches nothing; an unknown
 * candidate matches only the match-all wildcard. Comparison is
 * case-insensitive and ignores parameters.
 */
fun mimeMatchesFilter(candidateMimeType: String?, filter: String?): Boolean {
    val normalizedFilter = normalizeMimeType(filter) ?: return false
    if (normalizedFilter == "*/*") return true
    val candidate = normalizeMimeType(candidateMimeType) ?: return false
    if (normalizedFilter.endsWith("/*")) {
        return candidate.substringBefore('/') == normalizedFilter.substringBefore('/')
    }
    return candidate == normalizedFilter
}

/**
 * True if [candidateMimeType] satisfies any of [filters]. A null/empty
 * filter list (or one with only blank entries) means "no restriction" and
 * matches everything.
 */
fun mimeMatchesAnyFilter(candidateMimeType: String?, filters: Collection<String?>?): Boolean {
    val effective = filters?.mapNotNull { normalizeMimeType(it) }.orEmpty()
    if (effective.isEmpty()) return true
    return effective.any { mimeMatchesFilter(candidateMimeType, it) }
}

/**
 * Resolves the effective filter list for a picker intent: a non-empty
 * `Intent.EXTRA_MIME_TYPES` array is more specific than `intent.type` and
 * wins (per the Android contract, where `intent.type` is then usually the
 * match-all wildcard); otherwise the intent type alone is the filter. An
 * empty result means unrestricted.
 */
fun effectiveMimeFilters(intentType: String?, extraMimeTypes: Array<String>?): List<String> {
    val extras = extraMimeTypes?.mapNotNull { normalizeMimeType(it) }.orEmpty()
    if (extras.isNotEmpty()) return extras
    return listOfNotNull(normalizeMimeType(intentType))
}
