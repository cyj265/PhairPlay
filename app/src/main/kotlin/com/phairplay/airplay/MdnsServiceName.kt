package com.phairplay.airplay

/**
 * MdnsServiceName — rules for the mDNS instance names PhairPlay registers.
 *
 * WHY: On Android 14 the television registers its own remote-control service
 * (`_androidtvremote2._tcp`) under the device name, and the platform mDNS daemon checks the
 * instance name for uniqueness across all service types. A receiver that advertises
 * `_airplay._tcp` under the bare device name is rejected with a NameConflictException and
 * stays invisible in every AirPlay picker (issue #23). The ` (AirPlay)` suffix makes the
 * instance name unique on the device while keeping the owner's name readable.
 *
 * WHY THE LENGTH RULES: a DNS-SD instance label is limited to 63 octets (RFC 6763). The
 * RAOP name additionally carries the `MAC@` prefix (13 octets), so a long device name has to
 * be shortened before the name is registered.
 *
 * This object holds no Android dependencies so it can be unit-tested on the JVM.
 */
internal object MdnsServiceName {

    /** Maximum length of a DNS-SD instance label in UTF-8 octets (RFC 6763 §4.1.1). */
    const val MAX_LENGTH = 63

    /** Suffix that keeps the `_airplay._tcp` instance name distinct from the platform's own services. */
    const val AIRPLAY_SUFFIX = " (AirPlay)"

    /**
     * Instance name of the `_airplay._tcp` service.
     *
     * @param displayName The name the owner gave the device.
     * @param attempt Registration attempt, starting at `0`. The first attempt uses the plain
     *   suffix; every further attempt gets its own number so a name that is already taken on
     *   the network is not tried twice (issue #23).
     */
    fun airPlayInstanceName(displayName: String, attempt: Int = 0): String {
        val suffix = if (attempt <= 0) AIRPLAY_SUFFIX else " (AirPlay ${attempt + 1})"
        return withSuffix(displayName, suffix)
    }

    /**
     * Instance name of the `_raop._tcp` service.
     *
     * The AirPlay protocol requires the format `"<MACADDRESS_NOCOLONS>@<DeviceName>"`. The
     * device part is the same name as the `_airplay._tcp` instance uses, shortened as needed
     * so the whole label stays within [MAX_LENGTH] octets.
     *
     * @param macHex MAC address without colons (the advertised device id).
     * @param displayName The name the owner gave the device.
     */
    fun raopInstanceName(macHex: String, displayName: String): String {
        val prefix = "$macHex@"
        val room = (MAX_LENGTH - prefix.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
        val name = truncateUtf8(airPlayInstanceName(displayName), room).trim()
        return prefix + name
    }

    /**
     * Appends [suffix] to [displayName] and keeps the result within [MAX_LENGTH] octets.
     *
     * WHY the name is shortened and not the suffix: the suffix carries the information that
     * makes the name unique — the part that may be cut is the name the owner chose.
     */
    private fun withSuffix(displayName: String, suffix: String): String {
        val room = (MAX_LENGTH - suffix.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
        val base = truncateUtf8(displayName.trim(), room).trim()
        return if (base.isEmpty()) suffix.trim() else base + suffix
    }

    /**
     * Shortens [text] to at most [maxBytes] UTF-8 octets without splitting a code point.
     */
    private fun truncateUtf8(text: String, maxBytes: Int): String {
        if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
        val out = StringBuilder()
        var used = 0
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            val piece = String(Character.toChars(codePoint))
            val size = piece.toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            out.append(piece)
            used += size
            i += Character.charCount(codePoint)
        }
        return out.toString()
    }
}
