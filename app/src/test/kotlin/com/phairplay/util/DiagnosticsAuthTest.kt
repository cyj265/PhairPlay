package com.phairplay.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/**
 * DiagnosticsAuthTest — rules that gate the LAN diagnostics port (OP-01).
 *
 * WHY: the port used to be unauthenticated; these cases pin the new contract —
 * loopback may pass without a token, LAN clients must present the minted token,
 * and an unset/blank token never opens the door.
 */
class DiagnosticsAuthTest {

    @Test
    fun `generated token is 32 lowercase hex chars`() {
        val token = DiagnosticsAuth.generate()
        assertEquals(32, token.length)
        assertTrue(token.all { it in "0123456789abcdef" })
        assertTrue(DiagnosticsAuth.isUsableToken(token))
    }

    @Test
    fun `generated tokens are unique across draws`() {
        val tokens = (1..200).map { DiagnosticsAuth.generate() }
        assertEquals(tokens.size, tokens.toSet().size)
    }

    @Test
    fun `isUsableToken rejects blank and short values`() {
        assertFalse(DiagnosticsAuth.isUsableToken(null))
        assertFalse(DiagnosticsAuth.isUsableToken(""))
        assertFalse(DiagnosticsAuth.isUsableToken("   "))
        assertFalse(DiagnosticsAuth.isUsableToken("0123456789abcde"))   // 15 chars
        assertTrue(DiagnosticsAuth.isUsableToken("0123456789abcdef"))   // 16 chars
    }

    @Test
    fun `extract reads the token query parameter`() {
        val token = DiagnosticsAuth.extract("/log?token=abc123", emptyMap())
        assertEquals("abc123", token)
    }

    @Test
    fun `extract reads the query parameter among others`() {
        assertEquals("abc", DiagnosticsAuth.extract("/tail?x=1&token=abc&y=2", emptyMap()))
    }

    @Test
    fun `extract reads the X-Diag-Token header case-insensitively`() {
        val headers = mapOf("x-diag-token" to "  headertoken ")
        assertEquals("headertoken", DiagnosticsAuth.extract("/log", headers))
    }

    @Test
    fun `extract reads an Authorization Bearer token`() {
        val headers = mapOf("Authorization" to "Bearer bearer-token")
        assertEquals("bearer-token", DiagnosticsAuth.extract("/log", headers))
    }

    @Test
    fun `extract returns null when nothing carries a token`() {
        assertEquals(null, DiagnosticsAuth.extract("/log", emptyMap()))
        assertEquals(null, DiagnosticsAuth.extract("/log?token=", emptyMap()))
        assertEquals(null, DiagnosticsAuth.extract("/log", mapOf("Authorization" to "Basic xyz")))
    }

    @Test
    fun `matches accepts the same token and rejects a different one`() {
        val token = DiagnosticsAuth.generate(SecureRandom())
        assertTrue(DiagnosticsAuth.matches(token, token))
        assertTrue(DiagnosticsAuth.matches(token, " $token "))
        assertFalse(DiagnosticsAuth.matches(token, token + "x"))
        assertFalse(DiagnosticsAuth.matches(token, "wrong"))
    }

    @Test
    fun `matches refuses an unset expected token even when both sides are blank`() {
        assertFalse(DiagnosticsAuth.matches(null, null))
        assertFalse(DiagnosticsAuth.matches("", ""))
        assertFalse(DiagnosticsAuth.matches("short", "short"))
    }

    @Test
    fun `isLoopback accepts loopback addresses only`() {
        assertTrue(DiagnosticsAuth.isLoopback("127.0.0.1"))
        assertTrue(DiagnosticsAuth.isLoopback("127.12.34.56"))
        assertTrue(DiagnosticsAuth.isLoopback("::1"))
        assertTrue(DiagnosticsAuth.isLoopback("0:0:0:0:0:0:0:1"))
        assertTrue(DiagnosticsAuth.isLoopback("::ffff:127.0.0.1"))
        assertFalse(DiagnosticsAuth.isLoopback("192.168.10.10"))
        assertFalse(DiagnosticsAuth.isLoopback("10.0.0.1"))
        assertFalse(DiagnosticsAuth.isLoopback("127.0.0"))
        assertFalse(DiagnosticsAuth.isLoopback("127.999.0.1"))
        assertFalse(DiagnosticsAuth.isLoopback(null))
        assertFalse(DiagnosticsAuth.isLoopback(""))
    }

    @Test
    fun `isAllowed lets loopback in without a token`() {
        assertTrue(DiagnosticsAuth.isAllowed("0123456789abcdef", "127.0.0.1", null))
        assertTrue(DiagnosticsAuth.isAllowed("", "::1", null))
    }

    @Test
    fun `isAllowed requires the minted token from a LAN client`() {
        val token = "0123456789abcdef0123456789abcdef"
        assertTrue(DiagnosticsAuth.isAllowed(token, "192.168.10.10", token))
        assertFalse(DiagnosticsAuth.isAllowed(token, "192.168.10.10", null))
        assertFalse(DiagnosticsAuth.isAllowed(token, "192.168.10.10", "nope"))
        assertFalse(DiagnosticsAuth.isAllowed(null, "192.168.10.10", "anything"))
        assertFalse(DiagnosticsAuth.isAllowed("", "192.168.10.10", ""))
    }

    @Test
    fun `generated token is presentable and parseable end to end`() {
        val token = DiagnosticsAuth.generate()
        val extracted = DiagnosticsAuth.extract("/?token=$token", emptyMap())
        assertNotNull(extracted)
        assertTrue(DiagnosticsAuth.isAllowed(token, "192.168.10.10", extracted))
    }
}
