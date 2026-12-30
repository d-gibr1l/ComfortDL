package com.comfort.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class PrivatePinTest {

    @Test
    fun isValidPin_acceptsFourToEightDigitsOnly() {
        assertFalse(PrivateVault.isValidPin(""))
        assertFalse(PrivateVault.isValidPin("123"))
        assertTrue(PrivateVault.isValidPin("1234"))
        assertTrue(PrivateVault.isValidPin("123456"))
        assertTrue(PrivateVault.isValidPin("12345678"))
        assertFalse(PrivateVault.isValidPin("123456789"))
        assertFalse(PrivateVault.isValidPin("12a4"))
        assertFalse(PrivateVault.isValidPin("12 4"))
    }

    @Test
    fun hashPin_isDeterministicForSameSaltAndDiffersAcrossSaltsOrPins() {
        val saltA = ByteArray(16) { it.toByte() }
        val saltB = ByteArray(16) { (it + 1).toByte() }
        val h1 = PrivateVault.hashPin("2580", saltA)
        val h2 = PrivateVault.hashPin("2580", saltA)
        val hWrongPin = PrivateVault.hashPin("2581", saltA)
        val hOtherSalt = PrivateVault.hashPin("2580", saltB)

        assertArrayEquals(h1, h2)
        assertFalse(MessageDigest.isEqual(h1, hWrongPin))
        assertFalse(MessageDigest.isEqual(h1, hOtherSalt))
    }

    @Test
    fun pinLockoutDurationMs_escalatesAfterFiveFailedAttempts() {
        assertEquals(0L, PrivateVault.pinLockoutDurationMs(0))
        assertEquals(0L, PrivateVault.pinLockoutDurationMs(4))
        assertEquals(30_000L, PrivateVault.pinLockoutDurationMs(5))
        assertEquals(60_000L, PrivateVault.pinLockoutDurationMs(6))
        assertEquals(300_000L, PrivateVault.pinLockoutDurationMs(7))
        assertEquals(300_000L, PrivateVault.pinLockoutDurationMs(12))
    }

    @Test
    fun computePinLockoutRemainingMs_enforcesMonotonicAndRebootCooldown() {
        // Same boot: remaining counts down monotonically.
        assertEquals(20_000L, PrivateVault.computePinLockoutRemainingMs(130_000L, 4, 30_000L, 110_000L, 4))
        assertEquals(0L, PrivateVault.computePinLockoutRemainingMs(130_000L, 4, 30_000L, 130_000L, 4))
        // After reboot: cannot bypass cooldown by rebooting immediately.
        assertEquals(25_000L, PrivateVault.computePinLockoutRemainingMs(130_000L, 4, 30_000L, 5_000L, 5))
        assertEquals(0L, PrivateVault.computePinLockoutRemainingMs(130_000L, 4, 30_000L, 35_000L, 5))
    }
}
