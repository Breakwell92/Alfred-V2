package co.dbdigital.alfred.assistant.confirm

import kotlinx.coroutines.CancellationException

/** What Dan's spoken reply to a read-back means. */
enum class Answer { YES, NO, CHANGE, UNCLEAR }

private val CHANGE_PHRASES = listOf("change", "instead", "actually", "make it", "rewrite", "reword").map { it.split(' ') }
private val YES_PHRASES = listOf(
    "yes", "yeah", "yep", "yup", "sure", "send it", "go ahead", "do it", "please do", "correct", "ok", "okay",
    "fine", "that's right", "thats right",
).map { it.split(' ') }
private val NO_PHRASES = listOf(
    "no", "nope", "nah", "naw", "nay", "cancel", "don't", "do not", "stop", "leave it", "never mind", "forget it",
).map { it.split(' ') }

private fun words(utterance: String): List<String> = utterance.lowercase()
    .replace('’', '\'')
    .replace(Regex("[^a-z0-9']+"), " ")
    .split(' ')
    .map { it.trim('\'') }
    .filter { it.isNotEmpty() }

private fun containsPhrase(words: List<String>, phrase: List<String>): Boolean =
    (0..words.size - phrase.size).any { i -> phrase.indices.all { words[i + it] == phrase[it] } }

/** The only words a keyword yes may contain; anything else ("yeah nah", "ok what", "okay google") goes to the fallback. */
private val AGREEMENT_WORDS = setOf(
    "yes", "yeah", "yep", "yup", "sure", "ok", "okay", "please", "send", "it", "go", "ahead", "do", "correct",
    "thanks", "thank", "you", "that's", "thats", "fine", "right",
)

/** A yes only counts when every word is agreement and it isn't a question; otherwise the fallback decides. */
private fun isPlainYes(utterance: String, w: List<String>): Boolean =
    !utterance.trimEnd().endsWith("?") && w.all { it in AGREEMENT_WORDS }

/** The answer when the keywords settle it, or null when they don't (both yes and no words, or neither). */
fun classifyByKeywords(utterance: String): Answer? {
    val w = words(utterance)
    val sayWithMore = w.indexOf("say").let { it in 0 until w.lastIndex }
    if (sayWithMore || CHANGE_PHRASES.any { containsPhrase(w, it) }) return Answer.CHANGE
    val yes = YES_PHRASES.any { containsPhrase(w, it) }
    val no = NO_PHRASES.any { containsPhrase(w, it) }
    return when {
        yes && !no -> if (isPlainYes(utterance, w)) Answer.YES else null
        no && !yes -> Answer.NO
        else -> null
    }
}

/**
 * Decides what an utterance means when the keywords don't. It only ever sees Dan's words: draft fields
 * (email subjects, senders) can come from third parties and must not reach the classifier.
 */
fun interface AnswerFallback {
    suspend fun classify(utterance: String): Answer
}

/** Keywords first; the fallback only when they don't settle it. Any fallback failure is [Answer.UNCLEAR]. */
class AnswerClassifier(private val fallback: AnswerFallback) {
    suspend fun classify(utterance: String): Answer {
        classifyByKeywords(utterance)?.let { return it }
        return try {
            fallback.classify(utterance)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Answer.UNCLEAR
        }
    }
}
