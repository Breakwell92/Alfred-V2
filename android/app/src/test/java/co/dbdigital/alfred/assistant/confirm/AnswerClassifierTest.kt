package co.dbdigital.alfred.assistant.confirm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnswerClassifierTest {
    private class Fallback(var answer: Answer = Answer.UNCLEAR, val failure: Throwable? = null) : AnswerFallback {
        var calls = 0
        override suspend fun classify(utterance: String): Answer {
            calls++
            failure?.let { throw it }
            return answer
        }
    }

    @Test fun plainYes() = assertEquals(Answer.YES, classifyByKeywords("Yes please"))
    @Test fun plainNo() = assertEquals(Answer.NO, classifyByKeywords("no thanks"))
    @Test fun yesWithChangeIsChange() = assertEquals(Answer.CHANGE, classifyByKeywords("yes but make it say seven"))
    @Test fun dontSendItIsUnsettled() = assertNull(classifyByKeywords("don't send it"))
    @Test fun yesButIsUnsettled() {
        assertNull(classifyByKeywords("yes but Sam"))
        assertNull(classifyByKeywords("yes except Sam"))
    }
    @Test fun mumbleIsUnsettled() = assertNull(classifyByKeywords("hmm"))

    @Test fun qualifiedYesIsUnsettled() {
        listOf("I'm not sure", "not ok", "that's not correct", "are you sure?", "send it to Tom", "do it later",
            "yes I think so go ahead then", "ok but to Tom not Sam", "not yet, okay?").forEach {
            assertNull(it, classifyByKeywords(it))
        }
    }

    @Test fun shortYesStaysYes() {
        listOf("Yes please", "yeah send it", "go ahead", "ok").forEach { assertEquals(it, Answer.YES, classifyByKeywords(it)) }
    }

    @Test fun yesNeedsEveryWordToBeAgreement() {
        assertNull(classifyByKeywords("yes that's wrong"))
        assertNull(classifyByKeywords("ok what"))
        assertNull(classifyByKeywords("okay google"))
        assertNull(classifyByKeywords("yes send it to Tom"))
        assertNull(classifyByKeywords("thanks"))
    }

    @Test fun nahIsNo() {
        assertEquals(Answer.NO, classifyByKeywords("nah"))
        assertEquals(Answer.NO, classifyByKeywords("naw"))
        assertEquals(Answer.NO, classifyByKeywords("nay"))
        assertNotEquals(Answer.YES, classifyByKeywords("yeah nah"))
    }

    @Test fun agreementPhrasesAreYes() {
        listOf("yes please send it", "yeah go ahead", "that's fine", "thats fine", "yes thank you", "sure do it",
            "okay that's right", "correct").forEach { assertEquals(it, Answer.YES, classifyByKeywords(it)) }
    }

    @Test fun wholeWordsOnly() {
        assertNull(classifyByKeywords("I know nothing"))
        assertEquals(Answer.YES, classifyByKeywords("Okay."))
        assertEquals(Answer.YES, classifyByKeywords("ok!"))
        assertNull(classifyByKeywords("okayish"))
    }

    @Test fun phrasesAndPunctuation() {
        assertEquals(Answer.YES, classifyByKeywords("Go ahead!"))
        assertEquals(Answer.NO, classifyByKeywords("Never mind."))
        assertEquals(Answer.NO, classifyByKeywords("Don’t."))
        assertEquals(Answer.CHANGE, classifyByKeywords("Actually, wait"))
    }

    @Test fun sayNeedsWordsAfterIt() {
        assertEquals(Answer.CHANGE, classifyByKeywords("say seven instead"))
        assertEquals(Answer.CHANGE, classifyByKeywords("say hello"))
        assertNull(classifyByKeywords("hmm say"))
        assertNull(classifyByKeywords("yes say"))
    }

    @Test fun fallbackUsedWhenUnsettled() = runTest {
        val fb = Fallback(Answer.NO)
        assertEquals(Answer.NO, AnswerClassifier(fb).classify("hmm"))
        assertEquals(1, fb.calls)
    }

    @Test fun fallbackFailureIsUnclear() = runTest {
        val fb = Fallback(failure = IllegalStateException("boom"))
        assertEquals(Answer.UNCLEAR, AnswerClassifier(fb).classify("hmm"))
    }

    @Test fun cancellationPropagates() = runTest {
        val fb = Fallback(failure = CancellationException("stop"))
        var thrown: Throwable? = null
        try { AnswerClassifier(fb).classify("hmm") } catch (e: CancellationException) { thrown = e }
        assertEquals("stop", thrown?.message)
    }

    @Test fun keywordsSkipFallback() = runTest {
        val fb = Fallback(Answer.NO)
        assertEquals(Answer.YES, AnswerClassifier(fb).classify("yes"))
        assertEquals(0, fb.calls)
    }
}
