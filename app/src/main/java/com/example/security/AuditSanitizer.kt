package com.example.security

object AuditSanitizer {
    private val CONTROL_CHARS_REGEX = Regex("[\\r\\n\\t\\p{Cntrl}]+")
    private val MULTISPACE_REGEX = Regex(" {2,}")

    fun sanitize(input: String?, maxLength: Int = 180): String {
        if (input.isNullOrBlank()) return ""
        val cleaned = input
            .replace(CONTROL_CHARS_REGEX, " ")
            .replace(MULTISPACE_REGEX, " ")
            .trim()
        return if (cleaned.length > maxLength) cleaned.take(maxLength) else cleaned
    }
}
