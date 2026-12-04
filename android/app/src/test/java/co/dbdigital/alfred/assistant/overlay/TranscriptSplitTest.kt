package co.dbdigital.alfred.assistant.overlay

import co.dbdigital.alfred.llm.Role
import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptSplitTest {
    @Test
    fun emptyTranscriptHasNoQuestion() =
        assertEquals(TranscriptSplit(emptyList(), null, emptyList()), splitTranscript(emptyList()))

    @Test
    fun alfredAloneHasNoQuestion() = assertEquals(
        TranscriptSplit(emptyList(), null, listOf("I didn't catch that.")),
        splitTranscript(listOf(Role.ASSISTANT to "I didn't catch that.")),
    )

    @Test
    fun latestQuestionSplitsEarlierTurnsFromTheCurrentOne() = assertEquals(
        TranscriptSplit(
            earlier = listOf(Role.USER to "q1", Role.ASSISTANT to "a1"),
            question = "q2",
            since = listOf("read-back", "a2"),
        ),
        splitTranscript(
            listOf(
                Role.USER to "q1",
                Role.ASSISTANT to "a1",
                Role.USER to "q2",
                Role.ASSISTANT to "read-back",
                Role.ASSISTANT to "a2",
            ),
        ),
    )
}
