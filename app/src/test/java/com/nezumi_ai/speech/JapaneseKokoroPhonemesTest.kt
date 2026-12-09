package com.nezumi_ai.speech

import jp.hiroshiba.voicevoxcore.AccentPhrase
import jp.hiroshiba.voicevoxcore.Mora
import org.junit.Assert.assertEquals
import org.junit.Test

class JapaneseKokoroPhonemesTest {
    private fun mora(consonant: String?, vowel: String) = Mora().apply {
        this.consonant = consonant
        this.vowel = vowel
    }

    @Test
    fun convertsMorasAndPauses() {
        val first = AccentPhrase().apply {
            moras = listOf(mora("sh", "i"), mora("ky", "a"), mora(null, "N"))
            pauseMora = mora(null, "pau")
        }
        val second = AccentPhrase().apply {
            moras = listOf(mora(null, "cl"), mora("g", "A"))
        }
        assertEquals("ɕikʲaɴ, ʔɡa", JapaneseKokoroPhonemes.fromPhrases(listOf(first, second)))
    }
}
