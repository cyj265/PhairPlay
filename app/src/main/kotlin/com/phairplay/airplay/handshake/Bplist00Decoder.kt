package com.phairplay.airplay.handshake

/**
 * Bplist00Decoder — pure-Kotlin decoder for Apple binary property lists ("bplist00").
 *
 * WHY: dd-plist's binary reader compiles to a D8-desugared synthetic lambda class
 * (`BinaryPropertyListParser$$ExternalSyntheticLambda0`); on ROMs where that class is
 * missing the handshake dies with NoClassDefFoundError. Decoding the binary form here
 * removes dd-plist from the network-facing decode path (dd-plist stays for XML and
 * for encoding).
 *
 * SECURITY: the input is untrusted network data. Every offset, count and length is
 * bounds-checked, the walk is depth-limited, repeated references are memoised so a
 * DAG cannot explode, and reference cycles are rejected. All failures throw
 * IllegalArgumentException so the RTSP layer can answer 400.
 *
 * Result mapping matches what PlistCodec produced with dd-plist before: dict ->
 * LinkedHashMap<String, Any?>, array/set -> List<Any?>, data -> ByteArray, ASCII/UTF-16
 * string -> String, int -> Long, real/date -> Double, bool -> Boolean, null -> null.
 */
internal object Bplist00Decoder {

    private const val HEADER_BYTES = 8
    private const val TRAILER_BYTES = 32
    private const val MAX_DEPTH = 64

    private val MAGIC = byteArrayOf(
        'b'.code.toByte(), 'p'.code.toByte(), 'l'.code.toByte(), 'i'.code.toByte(),
        's'.code.toByte(), 't'.code.toByte(), '0'.code.toByte(), '0'.code.toByte()
    )

    /** True when [bytes] starts with the `bplist00` magic. */
    fun isBinary(bytes: ByteArray): Boolean =
        bytes.size >= HEADER_BYTES && MAGIC.indices.all { bytes[it] == MAGIC[it] }

    /** Decodes a binary plist and returns its root object (any plist type). */
    fun decode(bytes: ByteArray): Any? {
        require(isBinary(bytes)) { "not a bplist00 payload" }
        return Reader(bytes).root()
    }

    private class Reader(private val bytes: ByteArray) {
        private val trailerStart = bytes.size - TRAILER_BYTES
        private val offsetIntSize: Int
        private val objectRefSize: Int
        private val numObjects: Long
        private val topObject: Long
        private val offsetTableOffset: Long
        private val memo = HashMap<Int, Any?>()
        private val visiting = HashSet<Int>()

        init {
            require(trailerStart >= HEADER_BYTES) { "bplist truncated" }
            offsetIntSize = u8(trailerStart + 6)
            objectRefSize = u8(trailerStart + 7)
            numObjects = u64(trailerStart + 8)
            topObject = u64(trailerStart + 16)
            offsetTableOffset = u64(trailerStart + 24)
            require(offsetIntSize in 1..8 && objectRefSize in 1..8) { "unsupported integer width" }
            require(numObjects in 1..bytes.size.toLong()) { "bad object count" }
            require(topObject in 0 until numObjects) { "bad root reference" }
            require(offsetTableOffset >= HEADER_BYTES) { "bad offset table" }
            require(offsetTableOffset + numObjects * offsetIntSize <= trailerStart.toLong()) {
                "offset table out of range"
            }
        }

        fun root(): Any? = objectAt(topObject.toInt(), 0)

        private fun objectAt(index: Int, depth: Int): Any? {
            require(depth <= MAX_DEPTH) { "plist nesting too deep" }
            if (memo.containsKey(index)) return memo[index]
            require(index >= 0 && index < numObjects) { "object reference out of range" }
            require(visiting.add(index)) { "plist reference cycle" }
            try {
                val value = parse(offsetOf(index), depth)
                memo[index] = value
                return value
            } finally {
                visiting.remove(index)
            }
        }

        private fun parse(offset: Int, depth: Int): Any? {
            require(offset >= HEADER_BYTES && offset < offsetTableOffset) { "object offset out of range" }
            val marker = u8(offset)
            val hi = marker ushr 4
            val lo = marker and 0x0F
            return when (hi) {
                0x0 -> when (lo) {
                    0x0, 0xF -> null
                    0x8 -> false
                    0x9 -> true
                    else -> throw IllegalArgumentException("unsupported marker 0x%02x".format(marker))
                }
                0x1 -> readInt(offset, lo)
                0x2 -> readReal(offset, lo)
                0x3 -> {
                    require(lo == 3) { "unsupported date width" }
                    Double.fromBits(u64(offset + 1))
                }
                0x4 -> {
                    val (len, start) = length(offset, lo)
                    requireInObject(start, len.toLong())
                    bytes.copyOfRange(start, start + len)
                }
                0x5 -> {
                    val (len, start) = length(offset, lo)
                    requireInObject(start, len.toLong())
                    String(bytes, start, len, Charsets.US_ASCII)
                }
                0x6 -> {
                    val (chars, start) = length(offset, lo)
                    requireInObject(start, chars.toLong() * 2)
                    String(bytes, start, chars * 2, Charsets.UTF_16BE)
                }
                0x8 -> readUnsigned(offset + 1, lo + 1)  // UID
                0xA, 0xB, 0xC -> readArray(offset, lo, depth)
                0xD -> readDict(offset, lo, depth)
                else -> throw IllegalArgumentException("unsupported marker 0x%02x".format(marker))
            }
        }

        private fun readInt(offset: Int, lo: Int): Long {
            require(lo in 0..3) { "unsupported int width" }
            return readUnsigned(offset + 1, 1 shl lo)
        }

        private fun readReal(offset: Int, lo: Int): Double = when (lo) {
            2 -> Float.fromBits(readUnsigned(offset + 1, 4).toInt()).toDouble()
            3 -> Double.fromBits(u64(offset + 1))
            else -> throw IllegalArgumentException("unsupported real width")
        }

        private fun readArray(offset: Int, lo: Int, depth: Int): List<Any?> {
            val (count, start) = length(offset, lo)
            val refsBytes = count.toLong() * objectRefSize
            requireInObject(start, refsBytes)
            return (0 until count).map { i ->
                objectAt(readRef(start + i * objectRefSize), depth + 1)
            }
        }

        private fun readDict(offset: Int, lo: Int, depth: Int): Map<String, Any?> {
            val (count, start) = length(offset, lo)
            val refBytes = count.toLong() * objectRefSize
            requireInObject(start, refBytes * 2)
            val valuesStart = start + count * objectRefSize
            val result = LinkedHashMap<String, Any?>(count)
            for (i in 0 until count) {
                val key = objectAt(readRef(start + i * objectRefSize), depth + 1)
                require(key is String) { "dictionary key is not a string" }
                result[key] = objectAt(readRef(valuesStart + i * objectRefSize), depth + 1)
            }
            return result
        }

        /** Reads a marker length nibble: inline count, or an extended int object at +1. */
        private fun length(offset: Int, lo: Int): Pair<Int, Int> {
            if (lo != 0x0F) return lo to (offset + 1)
            val intMarker = u8(offset + 1)
            val intLo = intMarker and 0x0F
            require((intMarker ushr 4) == 0x1 && intLo in 0..3) { "bad extended length" }
            val size = 1 shl intLo
            val value = readUnsigned(offset + 2, size)
            require(value in 0..bytes.size.toLong()) { "object length out of range" }
            return value.toInt() to (offset + 2 + size)
        }

        private fun readRef(pos: Int): Int = readUnsigned(pos, objectRefSize).toInt()

        private fun offsetOf(index: Int): Int {
            val pos = offsetTableOffset + index.toLong() * offsetIntSize
            require(pos >= 0 && pos + offsetIntSize <= trailerStart.toLong()) { "offset table entry out of range" }
            return readUnsigned(pos.toInt(), offsetIntSize).toInt()
        }

        private fun requireInObject(start: Int, len: Long) {
            require(len >= 0 && start >= HEADER_BYTES && start.toLong() + len <= offsetTableOffset) {
                "object data out of range"
            }
        }

        private fun u8(pos: Int): Int {
            require(pos >= 0 && pos < bytes.size) { "read past end" }
            return bytes[pos].toInt() and 0xFF
        }

        private fun readUnsigned(pos: Int, size: Int): Long {
            require(size in 1..8 && pos >= 0 && pos + size <= bytes.size) { "read past end" }
            var value = 0L
            for (i in 0 until size) value = (value shl 8) or (bytes[pos + i].toLong() and 0xFF)
            return value
        }

        private fun u64(pos: Int): Long = readUnsigned(pos, 8)
    }
}
