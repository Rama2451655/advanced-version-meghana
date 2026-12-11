package com.riya.assistant.ai

/**
 * Turns any assistant name into 10 spoken/misspelled variants (offline, deterministic, same result every time),
 * and gives rough English pronunciations so the background wake-word engine can listen for the new name too.
 */
object WakeNameVariants {

    fun clean(name: String): String =
        name.trim().lowercase().filter { it.isLetter() || it == ' ' }.replace(Regex("\\s+"), " ").trim()

    fun generate(name: String, count: Int = 10): List<String> {
        val base = clean(name)
        if (base.length < 2) return emptyList()
        val out = LinkedHashSet<String>()
        fun add(v: String) {
            val c = v.trim().replace(Regex("\\s+"), " ")
            if (c.length >= 2 && c != base) out.add(c)
        }
        // 1. sound-alike spelling swaps (how speech recognizers and people spell the same sound)
        val rules = listOf(
            "gh" to "g", "ph" to "f", "f" to "ph", "ck" to "k", "k" to "c", "c" to "k", "w" to "v", "v" to "w",
            "th" to "t", "sh" to "s", "ee" to "i", "i" to "ee", "oo" to "u", "y" to "i", "i" to "y", "z" to "s", "s" to "z", "h" to ""
        )
        for ((a, b) in rules) {
            var i = base.indexOf(a)
            while (i >= 0) { add(base.replaceRange(i, i + a.length, b)); i = base.indexOf(a, i + 1) }
        }
        // 2. vowel changes
        val swaps = mapOf('a' to "eu", 'e' to "ai", 'i' to "ey", 'o' to "ua", 'u' to "oa")
        base.forEachIndexed { i, ch -> swaps[ch]?.forEach { add(base.replaceRange(i, i + 1, it.toString())) } }
        // 3. ending / doubling / splitting
        if (base.last() in "aeiou") { add(base.dropLast(1)); add(base + base.last()) } else add(base + "a")
        base.forEachIndexed { i, ch -> if (ch in "aeiou") add(base.substring(0, i + 1) + ch + base.substring(i + 1)) }
        base.forEachIndexed { i, ch -> if (ch != ' ' && ch !in "aeiou") add(base.substring(0, i + 1) + ch + base.substring(i + 1)) }
        if (!base.contains(' ') && base.length >= 5) { val m = base.length / 2; add(base.substring(0, m) + " " + base.substring(m)) }
        // 4. fillers so even very short names reach 10
        for (i in base.indices) add(base.removeRange(i, i + 1))
        for (i in 0 until base.length - 1) add(base.substring(0, i) + base[i + 1] + base[i] + base.substring(i + 2))
        for (i in 1 until base.length) add(base.substring(0, i) + "h" + base.substring(i))
        return out.take(count)
    }
}

/** Very rough letters -> ARPAbet (the phone set the wake-word model uses). Several vowel guesses per word. */
object SimpleG2P {
    private val stressed = mapOf(
        'a' to listOf("AA1", "AE1", "EY1"), 'e' to listOf("EH1", "IY1"), 'i' to listOf("IY1", "IH1", "AY1"),
        'o' to listOf("OW1", "AO1"), 'u' to listOf("UW1", "AH1")
    )
    private val unstressed = mapOf('a' to "AH0", 'e' to "AH0", 'i' to "IH0", 'o' to "OW0", 'u' to "UW0")

    private fun consonant(c: Char, next: Char): List<String> = when (c) {
        'b' -> listOf("B"); 'c' -> listOf(if (next in "eiy") "S" else "K"); 'd' -> listOf("D"); 'f' -> listOf("F")
        'g' -> listOf("G"); 'h' -> listOf("HH"); 'j' -> listOf("JH"); 'k' -> listOf("K"); 'l' -> listOf("L")
        'm' -> listOf("M"); 'n' -> listOf("N"); 'p' -> listOf("P"); 'q' -> listOf("K"); 'r' -> listOf("R")
        's' -> listOf("S"); 't' -> listOf("T"); 'v' -> listOf("V"); 'w' -> listOf("W"); 'x' -> listOf("K", "S")
        'z' -> listOf("Z"); else -> emptyList()
    }

    fun pronunciations(word: String, max: Int = 2): List<String> {
        val w = word.lowercase().filter { it.isLetter() }
        if (w.isEmpty()) return emptyList()
        val seg = mutableListOf<String>()   // phones, or "V:x" vowel markers
        var i = 0
        while (i < w.length) {
            val c = w[i]
            val n = if (i + 1 < w.length) w[i + 1] else ' '
            when ("$c$n") {
                "sh" -> { seg += "SH"; i += 2; continue }
                "ch" -> { seg += "CH"; i += 2; continue }
                "th" -> { seg += "TH"; i += 2; continue }
                "ph" -> { seg += "F"; i += 2; continue }
                "gh" -> { seg += "G"; i += 2; continue }
                "kh" -> { seg += "K"; i += 2; continue }
                "ck" -> { seg += "K"; i += 2; continue }
                "ng" -> { seg += "NG"; i += 2; continue }
                "qu" -> { seg += "K"; seg += "W"; i += 2; continue }
                "ee" -> { seg += "V:i"; i += 2; continue }
                "oo" -> { seg += "V:u"; i += 2; continue }
            }
            when {
                c in "aeiou" -> {
                    val silentFinalE = c == 'e' && i == w.length - 1 && w.length > 3 && seg.any { it.startsWith("V:") }
                    if (!silentFinalE) seg += "V:$c"
                }
                c == 'y' -> seg += if (i == 0) "Y" else "V:i"
                else -> consonant(c, n).forEach { p -> if (seg.lastOrNull() != p) seg += p }
            }
            i++
        }
        val firstV = seg.indexOfFirst { it.startsWith("V:") }
        val options = if (firstV >= 0) stressed[seg[firstV][2]] ?: listOf("AH1") else listOf("")
        return options.take(max).map { opt ->
            seg.mapIndexed { idx, s ->
                if (!s.startsWith("V:")) s
                else if (idx == firstV) opt
                else unstressed[s[2]] ?: "AH0"
            }.joinToString(" ")
        }.distinct()
    }
}
