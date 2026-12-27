package com.aerolink.protocol

/**
 * Strict single-component filename validation and duplicate-safe naming.
 * Rejects path traversal, separators, NUL/control characters, AppleDouble metadata,
 * and overly long names before any file is written to storage.
 */
object SafeFileName {
    private const val MAX_NAME_LENGTH = 200
    private val INVALID_CHARS = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|', '\u0000')

    /**
     * Returns true if the archive member represents macOS AppleDouble / Finder metadata
     * that should be silently skipped rather than exposed to the user.
     */
    fun isIgnorableMetadata(rawPath: String): Boolean {
        val base = rawPath.substringAfterLast('/').substringAfterLast('\\')
        return base.isEmpty() ||
            base == "." ||
            base == ".." ||
            base.startsWith("._") ||
            base == ".DS_Store" ||
            rawPath.contains("__MACOSX/")
    }

    /**
     * Validates and sanitizes an incoming archive member or Ask FileName into a
     * single safe path component. Returns null when the entry should be rejected.
     */
    fun sanitize(rawPath: String): String? {
        if (rawPath.isBlank()) return null
        if (rawPath.contains('\u0000')) return null

        val normalized = rawPath.replace('\\', '/')
        val segments = normalized.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty()) return null
        if (segments.any { it == ".." }) return null

        val candidate = segments.last()
        if (isIgnorableMetadata(candidate)) return null

        val cleaned = buildString(candidate.length) {
            for (ch in candidate) {
                when {
                    ch in INVALID_CHARS -> append('_')
                    ch.code < 0x20 || ch.code == 0x7F -> return null
                    else -> append(ch)
                }
            }
        }.trim().trimEnd('.')

        if (cleaned.isEmpty() || cleaned == "." || cleaned == ".." || cleaned.startsWith('.')) {
            return null
        }

        // Prevent excessive filename length while preserving extension.
        return if (cleaned.length <= MAX_NAME_LENGTH) {
            cleaned
        } else {
            val dot = cleaned.lastIndexOf('.')
            if (dot in 1 until cleaned.length - 1) {
                val ext = cleaned.substring(dot).take(20)
                val stem = cleaned.substring(0, MAX_NAME_LENGTH - ext.length)
                stem + ext
            } else {
                cleaned.take(MAX_NAME_LENGTH)
            }
        }
    }

    /**
     * Generates a collision-free filename given a predicate indicating whether a
     * candidate already exists in the destination directory.
     */
    fun uniqueName(desired: String, exists: (String) -> Boolean): String {
        val safe = sanitize(desired) ?: "received_file"
        if (!exists(safe)) return safe

        val dot = safe.lastIndexOf('.')
        val stem = if (dot > 0) safe.substring(0, dot) else safe
        val ext = if (dot > 0) safe.substring(dot) else ""

        for (index in 1..9999) {
            val candidate = "$stem ($index)$ext"
            if (!exists(candidate)) return candidate
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }
}
