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
}
