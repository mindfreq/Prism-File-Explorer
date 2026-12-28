package com.raival.compose.file.explorer.screen.viewer.text

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream

class TextFileGuardTest {

    @Test
    fun knownSizeOverLimitIsRejected() {
        assertTrue(TextFileGuard.isKnownTooLarge(TextFileGuard.MAX_TEXT_BYTES + 1))
        assertFalse(TextFileGuard.isKnownTooLarge(TextFileGuard.MAX_TEXT_BYTES))
        // Unknown provider sizes must not be treated as "small"; the
        // streaming cap catches them instead.
        assertFalse(TextFileGuard.isKnownTooLarge(-1L))
        assertFalse(TextFileGuard.isKnownTooLarge(0L))
    }

    @Test
    fun readsUtf8WithinLimit() {
        val text = "héllo\nworld"
        val result = TextFileGuard.readBounded(
            ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)),
            limitBytes = 1024
        )
        assertEquals(text, result)
    }

    @Test
    fun exactlyAtLimitIsAllowed() {
        val bytes = ByteArray(100) { 'a'.code.toByte() }
        val result = TextFileGuard.readBounded(
            ByteArrayInputStream(bytes),
            limitBytes = 100
        )
        assertEquals(100, result.length)
    }

    @Test
    fun overLimitStreamThrowsInsteadOfTruncating() {
        val bytes = ByteArray(101) { 'a'.code.toByte() }
        try {
            TextFileGuard.readBounded(ByteArrayInputStream(bytes), limitBytes = 100)
            fail("Expected TooLargeException")
        } catch (expected: TextFileGuard.TooLargeException) {
            assertEquals(100L, expected.limitBytes)
        }
    }

    @Test
    fun limitCountsBytesNotCharacters() {
        // Each 'é' is two UTF-8 bytes; 60 of them exceed a 100-byte limit
        // even though the character count does not.
        val bytes = "é".repeat(60).toByteArray(Charsets.UTF_8)
        try {
            TextFileGuard.readBounded(ByteArrayInputStream(bytes), limitBytes = 100)
            fail("Expected TooLargeException")
        } catch (expected: TextFileGuard.TooLargeException) {
            // expected
        }
    }
}
