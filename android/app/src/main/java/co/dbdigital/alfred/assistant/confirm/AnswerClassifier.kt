package co.dbdigital.alfred.assistant.confirm

import co.dbdigital.alfred.tools.Draft
import kotlinx.coroutines.CancellationException

/** What Dan's spoken reply to "Send it?" means. */
enum class Answer { YES, NO, CHANGE, UNCLEAR }

private val CHANGE_PHRASES = listOf("change", "instead", "actually", "make it", "rewrite", "reword").map { it.split(' ') }
private val YES_PHRASES = listOf(
    "yes", "yeah", "yep", "yup", "sure", "send it", "go ahead", "do it", "please do", "correct", "ok", "okay",
).map { it.split(' ') }
private val NO_PHRASES = listOf(
    "no", "nope", "cancel", "don't", "do not", "stop", "leave it", "never mind", "forget it",
).map { it.split(' ') }

private fun words(utterance: String): List<String> = utterance.lowercase()
    .replace('’', '\'')
    .replace(Regex("[^a-z0-9']+"), " ")
    .split(' ')
    .map { it.trim('\'') }
    .filter { it.isNotEmpty() }

private fun containsPhrase(words: List<String>, phrase: List<String>): Boolean =
    (0..words.size - phrase.size).any { i -> phrase.indices.all { words[i + it] == phrase[it] } }

private val BLOCKERS = setOf("not", "dont", "cant", "wont", "wait", "hold", "hang", "later", "tomorrow", "to", "maybe", "unless", "if", "but", "except")

/** A yes only counts when it is short, unqualified and not a question; otherwise the fallback decides. */
private fun isPlainYes(utterance: String, w: List<String>): Boolean =
    w.size <= 4 && !utterance.trimEnd().endsWith("?") && w.none { it in BLOCKERS || it.endsWith("n't") }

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

/** Decides what an utterance means when the keywords don't. */
fun interface AnswerFallback {
    suspend fun classify(utterance: String, draft: Draft): Answer
}

/** Keywords first; the fallback only when they don't settle it. Any fallback failure is [Answer.UNCLEAR]. */
class AnswerClassifier(private val fallback: AnswerFallback) {
    suspend fun classify(utterance: String, draft: Draft): Answer {
        classifyByKeywords(utterance)?.let { return it }
        return try {
            fallback.classify(utterance, draft)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Answer.UNCLEAR
        }
    }
}
