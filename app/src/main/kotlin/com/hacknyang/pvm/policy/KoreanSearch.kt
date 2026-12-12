package com.hacknyang.pvm.policy

import java.text.Normalizer

/**
 * Search that suits Korean: "ㄴㅇㅂ" finds 네이버, and case does not matter. Only plain text that
 * the owner chose to be searchable (name, id, address) is passed in; never passwords or notes.
 */
object KoreanSearch {
    private const val SYLLABLE_FIRST = 0xAC00
    private const val SYLLABLE_LAST = 0xD7A3
    private const val PER_INITIAL = 21 * 28

    // The 19 initial consonants in syllable order, as compatibility jamo (what a keyboard types).
    private const val INITIALS = "ㄱㄲㄴㄷㄸㄹㅁㅂㅃㅅㅆㅇㅈㅉㅊㅋㅌㅍㅎ"

    private fun isInitial(c: Char) = c in INITIALS

    private fun initialOf(c: Char): Char? =
        if (c.code in SYLLABLE_FIRST..SYLLABLE_LAST) INITIALS[(c.code - SYLLABLE_FIRST) / PER_INITIAL] else null

    private fun normal(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFC).lowercase()

    /**
     * True when [query] is found in [text]. A query character that is a lone initial consonant
     * matches any syllable that starts with it, so "ㄴ버" and "ㄴㅇㅂ" both find 네이버.
     */
    fun matches(text: String, query: String): Boolean {
        val q = normal(query.trim())
        if (q.isEmpty()) return true
        val t = normal(text)
        if (q.none(::isInitial)) return t.contains(q)
        if (q.length > t.length) return false
        for (start in 0..t.length - q.length) {
            var ok = true
            for (i in q.indices) {
                val qc = q[i]
                val tc = t[start + i]
                if (qc == tc) continue
                if (isInitial(qc) && initialOf(tc) == qc) continue
                ok = false
                break
            }
            if (ok) return true
        }
        return false
    }
}
