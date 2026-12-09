package com.nezumi_ai.speech

import jp.hiroshiba.voicevoxcore.AccentPhrase

internal object JapaneseKokoroPhonemes {
    fun fromPhrases(phrases: List<AccentPhrase>): String = buildString {
        phrases.forEach { phrase ->
            phrase.moras.forEach { mora ->
                val consonant = mora.consonant.orEmpty()
                append(
                    when (consonant) {
                        "sh" -> "ɕ"
                        "ch" -> "ʨ"
                        "ts" -> "ʦ"
                        "j" -> "ʥ"
                        "f" -> "ɸ"
                        "ky" -> "kʲ"
                        "gy" -> "ɡʲ"
                        "ny" -> "ɲ"
                        "hy" -> "ç"
                        "by" -> "bʲ"
                        "py" -> "pʲ"
                        "my" -> "mʲ"
                        "ry" -> "rʲ"
                        "ty" -> "tʲ"
                        "dy" -> "dʲ"
                        "g" -> "ɡ"
                        else -> consonant
                    }
                )
                append(
                    when (mora.vowel) {
                        "N" -> "ɴ"
                        "cl" -> "ʔ"
                        else -> mora.vowel.lowercase()
                    }
                )
            }
            if (phrase.pauseMora != null) append(", ")
        }
    }.trim()
}
