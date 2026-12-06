package com.mayraa.data.jarvis

/**
 * Reads the user's spoken answer to an approval question. Anything that is not clearly a yes is not a yes:
 * - a short answer that starts or ends with a "no" word is NO ("no", "no thanks", "don't do that", "nahi", "mat karo"),
 *   so "I'm not sure" and "okay wait" are NO too; long sentences are UNCLEAR instead, so a song or a conversation in
 *   the background cannot reject a request by accident;
 * - YES only when the whole answer is a short yes ("yes", "okay", "go ahead", "haan", "haan kar do"), with nothing
 *   else in it;
 * - YES_ALL only for "approve all" (or "approve everything") said on its own;
 * - a risky action needs the fixed phrase [RISKY_PHRASE] ("yes, run it", "haan chalao"); a plain "yes" is not enough.
 *
 * Hindi and Hinglish answers count in both Latin and Devanagari script.
 */
object JarvisYesNo {
    enum class Decision { YES, YES_ALL, NO, UNCLEAR }

    /** What the user says to approve a risky action (punctuation and "please" / "Mayra" around it don't matter). */
    const val RISKY_PHRASE = "yes run it"

    /** Longer answers are sentences, not a yes. */
    private const val MAX_WORDS = 6

    private val noWords = setOf(
        "no", "nope", "nah", "not", "never", "nevermind", "reject", "rejected", "deny", "denied", "dont", "stop",
        "cancel", "negative", "decline", "wait", "hold", "hang", "later", "unsure", "maybe", "skip", "abort", "dunno",
        "nahi", "nahin", "nai", "na", "mat", "nako", "band", "chhodo", "chodo", "rehne",
        "नहीं", "नही", "ना", "मत", "बंद", "छोड़ो", "छोड़", "रहने", "रद्द", "नको"
    )
    private val strong = setOf(
        "yes", "yeah", "yep", "yup", "approve", "approved", "allow", "ok", "okay", "sure", "accept", "proceed", "confirm",
        "confirmed", "affirmative", "alright", "correct",
        "haan", "han", "haa", "ha", "hn", "haanji", "hanji", "ji", "bilkul", "theek", "thik", "sahi", "karo", "kardo",
        "chalao", "chalo",
        "हाँ", "हां", "हाँजी", "हांजी", "जी", "बिल्कुल", "ठीक", "सही", "करो", "चलाओ", "चलो"
    )
    private val filler = setOf(
        "please", "mayra", "jarvis", "hey", "go", "ahead", "do", "it", "that", "this", "run", "fine", "then", "thanks",
        "thank", "you", "now", "hai", "kar", "de", "dena",
        "है", "कर", "दो", "दे", "देना", "अब", "तो"
    )
    private val strongPhrases = listOf("go ahead", "do it", "run it")
    private val polite = setOf("please", "mayra", "jarvis", "hey")
    private val allPhrases = setOf(
        "approve all", "approve everything", "approve them all", "approve all of them",
        "sab approve", "sab approve karo", "approve sab", "सब अप्रूव करो", "सब मंजूर करो"
    )
    private val riskyPhrases = setOf(
        RISKY_PHRASE,
        "haan chalao", "haan chala do", "haan kar do", "haan karo", "chalao", "chala do", "kar do", "kardo",
        "हाँ चलाओ", "हां चलाओ", "हाँ कर दो", "हां कर दो", "चलाओ", "कर दो"
    )

    fun normalize(text: String?): String = text.orEmpty().lowercase()
        .replace('’', '\'').replace('‘', '\'')
        .replace(Regex("[^\\p{L}\\p{N}' ]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    fun parse(text: String?, risky: Boolean = false): Decision {
        val t = normalize(text)
        if (t.isEmpty()) return Decision.UNCLEAR
        val words = t.split(' ').filter { it.isNotBlank() }
        // a sentence is not an answer: the music, the TV or another person cannot reject a request by accident
        if (words.size > MAX_WORDS) return Decision.UNCLEAR
        val first = words.first()
        val last = words.last()
        if (first in noWords || last in noWords || first.endsWith("n't")) return Decision.NO
        val core = words.filter { it !in polite }.joinToString(" ")
        if (risky) return if (core in riskyPhrases) Decision.YES else Decision.UNCLEAR
        if (core in allPhrases) return Decision.YES_ALL
        val onlyYesWords = words.all { it in strong || it in filler }
        val saysYes = words.any { it in strong } || strongPhrases.any { " $t ".contains(" $it ") }
        return if (onlyYesWords && saysYes) Decision.YES else Decision.UNCLEAR
    }
}
