package dev.montb.basicsms.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Unit tests for [Recipients] and [SendStatus]: what can be sent to, and how a send stands. */
class RecipientsTest {

    @Test
    fun anOrdinaryNumberIsSendableAsTyped() {
        assertEquals(listOf("+1 (555) 010-1234"), Recipients.parse(" +1 (555) 010-1234 "))
    }

    @Test
    fun nothingOrNoDigitsIsNotSendable() {
        // An "smsto:" link with no number used to reach SmsManager and crash the app on Send.
        assertTrue(Recipients.parse("").isEmpty())
        assertTrue(Recipients.parse("   ").isEmpty())
        assertTrue(Recipients.parse("+-()").isEmpty())
        assertFalse(Recipients.isSendable("Bob"))
    }

    @Test
    fun severalNumbersInOneLinkAreSentToSeparately() {
        assertEquals(listOf("+15550101", "+15550102"), Recipients.parse("+15550101;+15550102"))
        assertEquals(listOf("+15550101", "+15550102"), Recipients.parse("+15550101, +15550102"))
    }

    @Test
    fun aRepeatedNumberIsSentToOnce() {
        assertEquals(listOf("5550101"), Recipients.parse("5550101;5550101"))
    }

    @Test
    fun invalidEntriesAreDroppedAndTheRestKept() {
        assertEquals(listOf("5550101"), Recipients.parse("Bob;5550101;"))
    }

    @Test
    fun serviceCodesWithStarAndHashAreSendable() {
        assertTrue(Recipients.isSendable("*123#"))
    }

    @Test
    fun theStoreTypeSaysWhetherAMessageIsStillSendingOrFailed() {
        assertEquals(SendStatus.NONE, SendStatus.fromType(1))     // inbox
        assertEquals(SendStatus.NONE, SendStatus.fromType(2))     // sent
        assertEquals(SendStatus.SENDING, SendStatus.fromType(4))  // outbox
        assertEquals(SendStatus.FAILED, SendStatus.fromType(5))   // failed
        assertEquals(SendStatus.SENDING, SendStatus.fromType(6))  // queued
    }
}
