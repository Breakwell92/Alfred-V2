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

    @Test fun completeNeedsEverythingIncludingServer() {
        val all = SetupStatus(true, true, true, true, true, true, true, true)
        assertEquals(true, all.complete)
        assertEquals(true, all.copy(isDefaultAssistant = null).complete)
        assertEquals(false, all.copy(isDefaultAssistant = false).complete)
        assertEquals(false, all.copy(serverConfigured = false).complete)
        assertEquals(false, all.copy(micGranted = false).complete)
    }

    @Test fun incompleteWithoutNotifications() {
        val all = SetupStatus(true, true, true, true, true, true, true, true)
        assertEquals(false, all.copy(notificationsGranted = false).complete)
        assertEquals(false, all.copy(exactAlarmsAllowed = false).complete)
    }

    @Test fun incompleteWithoutTexts() {
        val all = SetupStatus(true, true, true, true, true, true, true, true)
        assertEquals(false, all.copy(textsGranted = false).complete)
    }

    @Test fun notificationsAskedAutomaticallyOnceOnApi33Up() {
        assertEquals(true, shouldAutoAskNotifications(sdkInt = 33, granted = false, askedBefore = false))
        assertEquals(false, shouldAutoAskNotifications(sdkInt = 33, granted = false, askedBefore = true))
        assertEquals(false, shouldAutoAskNotifications(sdkInt = 35, granted = true, askedBefore = false))
        assertEquals(false, shouldAutoAskNotifications(sdkInt = 32, granted = false, askedBefore = false))
    }

    @Test fun stepsLeftCountsIncompleteSteps() {
        val all = SetupStatus(true, true, true, true, true, true, true, true)
        assertEquals(0, all.stepsLeft)
        assertEquals(0, all.copy(isDefaultAssistant = null).stepsLeft)
        assertEquals(1, all.copy(isDefaultAssistant = false).stepsLeft)
        assertEquals(8, SetupStatus(false, false, false, false, false, false, false, false).stepsLeft)
        assertEquals(2, all.copy(micGranted = false, textsGranted = false).stepsLeft)
    }
}
