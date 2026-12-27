package com.drdisagree.teledrive.core.media

private const val RANGE_PREFIX = "bytes="

/** The bytes a `Range` header asks for, or null when it cannot be satisfied. */
internal fun parseByteRange(header: String?, size: Long): LongRange? {
    val spec = header?.trim()?.takeIf { it.startsWith(RANGE_PREFIX) }
        ?.removePrefix(RANGE_PREFIX)
        ?.substringBefore(',')
        ?.trim()
        ?: return null

    val dash = spec.indexOf('-')
    if (dash < 0 || size <= 0) return null
    val startText = spec.take(dash)
    val endText = spec.substring(dash + 1)

    if (startText.isEmpty()) {
        val suffix = endText.toLongOrNull() ?: return null
        return (size - suffix).coerceAtLeast(0)..(size - 1)
    }

    val start = startText.toLongOrNull() ?: return null
    val end = endText.toLongOrNull()?.coerceAtMost(size - 1) ?: (size - 1)
    return if (start > end) null else start..end
}
