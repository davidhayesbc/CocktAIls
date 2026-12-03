package com.davidhayesbc.cocktails.core.model

private val word = Regex("""[\p{L}\p{M}]+(?:['’][\p{L}\p{M}]+)*""")
private val acronyms = setOf("ABV", "AOC", "DOC", "DOCG", "IPA", "DIPA", "NEIPA", "XO", "VS", "VSOP", "NAS", "BC", "BIB", "RTD", "NV", "II", "III", "IV", "VI", "VII", "VIII", "IX")

/** Format automated values, not user-authored fields or the source evidence itself. */
fun titleCaseBottleMetadata(value: String): String {
    val clean = value.trim()
    return word.replace(clean) { match ->
        val token = match.value
        val upper = token.uppercase()
        val lower = token.lowercase()
        val touchesDigit = clean.getOrNull(match.range.first - 1)?.isDigit() == true ||
            clean.getOrNull(match.range.last + 1)?.isDigit() == true
        when {
            touchesDigit || upper in acronyms -> token
            token == upper || token == lower -> lower.replaceFirstChar(Char::titlecase)
            else -> token
        }
    }
}
