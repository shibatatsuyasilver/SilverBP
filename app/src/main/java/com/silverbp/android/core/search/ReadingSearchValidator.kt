package com.silverbp.android.core.search

object ReadingSearchValidator {
    private val decimal = Regex("""(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)""")

    /**
     * Blank fields are unbounded. Reject malformed numbers, negative values,
     * overflow and reversed bounds before applying the filter. Use the same
     * conversion as the reading editor so an exact boundary remains inclusive.
     */
    fun parseRange(
        min: String,
        max: String,
        wholeNumbers: Boolean = false,
        convert: (Double) -> Double = { it },
    ): ValueRange? {
        fun parse(text: String): Double? {
            val input = text.trim()
            val value = if (wholeNumbers) {
                input.toIntOrNull()?.takeIf { it >= 0 }?.toDouble()
            } else {
                input.takeIf { decimal.matches(it) }?.replace(',', '.')?.toDoubleOrNull()
            } ?: return null
            return convert(value).takeIf { it.isFinite() && it >= 0 }
        }

        val lower = if (min.isBlank()) null else parse(min) ?: return null
        val upper = if (max.isBlank()) null else parse(max) ?: return null
        if (lower != null && upper != null && lower > upper) return null
        return ValueRange(lower, upper)
    }
}
