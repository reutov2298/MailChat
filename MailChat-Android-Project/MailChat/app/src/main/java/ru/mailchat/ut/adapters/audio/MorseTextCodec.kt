package ru.mailchat.ut.adapters.audio

/**
 * International Morse alphabet for plain-text acoustic diagnostics.
 * This codec deliberately has no byte framing, headers, checksum or UT semantics.
 */
internal object MorseTextCodec {
    data class Element(val dash: Boolean, val gapUnits: Int)

    private val alphabet = mapOf(
        'A' to ".-", 'B' to "-...", 'C' to "-.-.", 'D' to "-..", 'E' to ".",
        'F' to "..-.", 'G' to "--.", 'H' to "....", 'I' to "..", 'J' to ".---",
        'K' to "-.-", 'L' to ".-..", 'M' to "--", 'N' to "-.", 'O' to "---",
        'P' to ".--.", 'Q' to "--.-", 'R' to ".-.", 'S' to "...", 'T' to "-",
        'U' to "..-", 'V' to "...-", 'W' to ".--", 'X' to "-..-", 'Y' to "-.--",
        'Z' to "--.."
    )
    private val reverse = alphabet.entries.associate { it.value to it.key }

    fun patternFor(letter: Char): String? = alphabet[letter.uppercaseChar()]

    fun encode(text: String): List<Element> {
        require(text.isNotEmpty()) { "Morse text must not be empty" }
        require(text.all { it.uppercaseChar() in alphabet }) { "Only A-Z letters are supported" }
        val result = ArrayList<Element>()
        val normalized = text.uppercase()
        normalized.forEachIndexed { letterIndex, letter ->
            val pattern = alphabet.getValue(letter)
            pattern.forEachIndexed { markIndex, mark ->
                val isLastMark = markIndex == pattern.lastIndex
                val isLastLetter = letterIndex == normalized.lastIndex
                val gap = when {
                    !isLastMark -> 1
                    !isLastLetter -> 3
                    else -> 0
                }
                result += Element(dash = mark == '-', gapUnits = gap)
            }
        }
        return result
    }

    fun decodeLetter(durationsMs: List<Int>, dotMs: Int): Char? {
        if (durationsMs.isEmpty() || durationsMs.size > 4 || dotMs <= 0) return null
        val pattern = buildString {
            durationsMs.forEach { duration ->
                if (duration <= 0) return null
                append(if (duration.toDouble() / dotMs >= 2.0) '-' else '.')
            }
        }
        return reverse[pattern]
    }
}
