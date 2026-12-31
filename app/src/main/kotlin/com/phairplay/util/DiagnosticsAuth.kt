package com.phairplay.util

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Access rules for the LAN diagnostics server ([DiagnosticsServer.PORT]).
 *
 * WHY: the port used to answer any LAN client. It is now opt-in (settings,
 * default off) and while on it only serves:
 *  - loopback clients — `adb forward tcp:18099 tcp:8099` already needs a
 *    trusted USB/ADB channel, so the PC tooling keeps working without a token;
 *  - clients that present the per-install token, via `?token=…`, the
 *    `X-Diag-Token` header or `Authorization: Bearer …`.
 *
 * Kept free of Android types so the rules are plain JVM unit-test material.
 */
object DiagnosticsAuth {

    /** Query parameter and header that carry the token. */
    const val QUERY_PARAM = "token"
    const val HEADER = "X-Diag-Token"

    /** Anything shorter is treated as "no token yet" and regenerated. */
    const val MIN_TOKEN_LENGTH = 16

    private const val TOKEN_BYTES = 16

    /** 128-bit random token rendered as 32 lowercase hex characters. */
    fun generate(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        return bytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    }

    /** True when [token] is long enough to be a real secret. */
    fun isUsableToken(token: String?): Boolean = (token?.trim()?.length ?: 0) >= MIN_TOKEN_LENGTH

    /**
     * Pulls the presented token out of the request target or headers.
     * Query string wins, then [HEADER], then `Authorization: Bearer`.
     */
    fun extract(pathAndQuery: String, headers: Map<String, String>): String? {
        val query = pathAndQuery.substringAfter('?', "")
        if (query.isNotEmpty()) {
            for (pair in query.split('&')) {
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                if (pair.substring(0, idx) == QUERY_PARAM) {
                    val value = pair.substring(idx + 1)
                    if (value.isNotEmpty()) return value
                }
            }
        }
        headers.entries.firstOrNull { it.key.equals(HEADER, ignoreCase = true) }
            ?.value?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        val auth = headers.entries.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }
            ?.value?.trim()
        if (auth != null && auth.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true)) {
            return auth.substring(7).trim().takeIf { it.isNotEmpty() }
        }
        return null
    }

    /** Compares in constant time and refuses an unset or short expected token. */
    fun matches(expected: String?, provided: String?): Boolean {
        val exp = expected?.trim().orEmpty()
        val got = provided?.trim().orEmpty()
        if (!isUsableToken(exp) || got.isEmpty()) return false
        return MessageDigest.isEqual(exp.toByteArray(Charsets.UTF_8), got.toByteArray(Charsets.UTF_8))
    }

    /** `127.0.0.0/8` or `::1` (optionally IPv4-mapped). */
    fun isLoopback(remoteAddress: String?): Boolean {
        val addr = remoteAddress?.trim().orEmpty()
        if (addr.isEmpty()) return false
        if (addr == "::1" || addr == "0:0:0:0:0:0:0:1") return true
        if (addr.startsWith("::ffff:", ignoreCase = true)) return isLoopback(addr.substring(7))
        val parts = addr.split('.')
        if (parts.size != 4 || parts[0] != "127") return false
        return parts.all { p -> p.isNotEmpty() && p.all { it.isDigit() } && p.toInt() in 0..255 }
    }

    /** The single decision point: loopback is trusted, everything else needs the token. */
    fun isAllowed(expectedToken: String?, remoteAddress: String?, providedToken: String?): Boolean =
        isLoopback(remoteAddress) || matches(expectedToken, providedToken)
}
