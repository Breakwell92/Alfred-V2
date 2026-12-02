package co.dbdigital.alfred.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class SetupStatusTest {
    private val ours = "co.dbdigital.alfred"

    @Test fun matchesOurPackage() = assertEquals(
        true,
        isOurAssistant("co.dbdigital.alfred/co.dbdigital.alfred.assistant.AlfredVoiceInteractionService", ours),
    )

    @Test fun otherPackage() = assertEquals(
        false,
        isOurAssistant("com.google.android.googlequicksearchbox/com.google.Service", ours),
    )

    @Test fun nullIsUnknown() = assertEquals(null, isOurAssistant(null, ours))

    @Test fun malformedWithoutSlash() = assertEquals(false, isOurAssistant("co.dbdigital.alfred", ours))
}
