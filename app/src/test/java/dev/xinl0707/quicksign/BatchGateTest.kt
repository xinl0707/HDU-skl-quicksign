package dev.xinl0707.quicksign

import org.junit.Assert.*
import org.junit.Test

class BatchGateTest {
    @Test fun onlyExactSelectionCanSubmit() {
        val batch = BatchGate(listOf("", "second"))
        assertFalse(batch.claim("1234", setOf("")))
        assertFalse(batch.claim("1234", setOf("", "other")))
        assertFalse(batch.claim("1234", setOf("", "second", "third")))
        assertTrue(batch.claim("0123", setOf("second", "")))
        assertFalse(batch.claim("0123", setOf("", "second")))
        assertFalse(batch.claim("2345", setOf("", "second")))
    }
    @Test fun primaryCanBeDeselected() {
        val batch = BatchGate(listOf("second"))
        assertFalse(batch.claim("123", setOf("second")))
        assertFalse(batch.claim("12ab", setOf("second")))
        assertFalse(batch.claim("12345", setOf("second")))
        assertTrue(batch.claim("0000", setOf("second")))
    }
    @Test fun rejectsEmptyAndDuplicate() {
        assertThrows(IllegalArgumentException::class.java) { BatchGate(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { BatchGate(listOf("a", "a")) }
    }
}
