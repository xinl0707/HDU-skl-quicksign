package dev.xinl0707.quicksign

import org.junit.Assert.*
import org.junit.Test

class GuideTest {
    @Test fun noPendingStepForExistingOrFinishedInstall() {
        assertNull(GuideStep.restore(null))
    }
    @Test fun resumeEverySavedStep() {
        GuideStep.entries.forEach { assertEquals(it, GuideStep.restore(it.name)) }
    }
    @Test fun unknownStepRestartsTutorial() {
        assertEquals(GuideStep.START, GuideStep.restore("OLD_STEP"))
    }
    @Test fun homeAndVoiceSetupPrecedeLogin() {
        assertEquals(listOf("START", "ACCESS", "TOOLS", "MIMO", "ACCOUNT"),
            GuideStep.entries.map { it.name })
    }
    @Test fun settingsAndFirstLaunchShareDisclaimer() {
        val text = Disclaimer.TEXT_TEMPLATE
        assertTrue(text.startsWith(Disclaimer.intro))
        assertEquals(4, Disclaimer.sections.size)
        Disclaimer.sections.forEach { (title, body) ->
            assertTrue(text.contains("**$title**\n$body"))
        }
    }
}
