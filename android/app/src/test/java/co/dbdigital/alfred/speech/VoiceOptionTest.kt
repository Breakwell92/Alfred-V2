package co.dbdigital.alfred.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceOptionTest {
    @Test fun labelsAreNumberedInOrderWithFlags() {
        val options = voiceOptions(
            listOf(
                RawVoice("en-gb-x-rjs-network", networkRequired = true, notInstalled = false),
                RawVoice("en-gb-x-gba-local", networkRequired = false, notInstalled = false),
                RawVoice("en-gb-x-fis-local", networkRequired = false, notInstalled = true),
            ),
        )
        assertEquals(
            listOf(
                VoiceOption("en-gb-x-fis-local", "UK voice 1 (needs download)"),
                VoiceOption("en-gb-x-gba-local", "UK voice 2"),
                VoiceOption("en-gb-x-rjs-network", "UK voice 3 (online)"),
            ),
            options,
        )
    }

    @Test fun emptyListGivesNoOptions() {
        assertEquals(emptyList<VoiceOption>(), voiceOptions(emptyList()))
    }
}
