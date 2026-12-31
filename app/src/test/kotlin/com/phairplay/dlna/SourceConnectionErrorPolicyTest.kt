package com.phairplay.dlna

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Connection-level failures (refused / connect timeout / no route) must fail fast:
 * retrying the same URL only multiplies the connect timeout while the UPnP control
 * point keeps seeing PLAYING. Read timeouts and generic IO errors keep normal retries.
 */
class SourceConnectionErrorPolicyTest {

    @Test
    fun connectRefusedIsFatal() {
        assertTrue(SourceConnectionErrorPolicy.isConnectionFailure(ConnectException("Connection refused")))
    }

    @Test
    fun connectTimeoutIsFatal() {
        assertTrue(SourceConnectionErrorPolicy.isConnectionFailure(SocketTimeoutException("connect timed out")))
    }

    @Test
    fun wrappedConnectionFailureIsFatal() {
        val wrapped = IOException("source error", ConnectException("Failed to connect"))
        assertTrue(SourceConnectionErrorPolicy.isConnectionFailure(wrapped))
    }

    @Test
    fun noRouteToHostIsFatal() {
        assertTrue(SourceConnectionErrorPolicy.isConnectionFailure(java.net.NoRouteToHostException("no route")))
    }

    @Test
    fun readTimeoutIsNotFatal() {
        assertFalse(SourceConnectionErrorPolicy.isConnectionFailure(SocketTimeoutException("Read timed out")))
    }

    @Test
    fun dnsAndGenericIoAreNotFatal() {
        assertFalse(SourceConnectionErrorPolicy.isConnectionFailure(UnknownHostException("no such host")))
        assertFalse(SourceConnectionErrorPolicy.isConnectionFailure(IOException("unexpected end of stream")))
        assertFalse(SourceConnectionErrorPolicy.isConnectionFailure(null))
    }
}
