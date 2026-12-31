package com.phairplay.airplay.handshake

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Bplist00DecoderTest — the pure-Kotlin binary plist decoder against real writer output and
 * against hand-built edge cases (every marker, extended lengths, malformed trailers, cycles,
 * deep nesting).
 */
class Bplist00DecoderTest {

    // ─── Parity with the dd-plist writer (fixtures used by the handshake) ────

    @Test
    fun `rich map round-trips through the binary encoder`() {
        val key = ByteArray(16) { (it * 7).toByte() }
        val longData = ByteArray(40) { it.toByte() }
        val map = mapOf(
            "name" to "PhairPlay",
            "chinese" to "客厅电视盒子",
            "longString" to "a-string-longer-than-fifteen-characters",
            "zero" to 0L,
            "one" to 1L,
            "byteMax" to 255L,
            "shortMax" to 65535L,
            "intMax" to 0x7FFFFFFFL,
            "big" to 0x1E5A7FFFF7L,
            "negative" to -1L,
            "ratio" to 1.5,
            "enabled" to true,
            "disabled" to false,
            "key" to key,
            "longData" to longData,
            "list" to (0 until 20).map { it.toLong() },
            "nested" to listOf(listOf(1L, 2L), mapOf("inner" to "值"))
        )

        val decoded = PlistCodec.decode(PlistCodec.encode(map))

        assertEquals("PhairPlay", decoded["name"])
        assertEquals("客厅电视盒子", decoded["chinese"])
        assertEquals("a-string-longer-than-fifteen-characters", decoded["longString"])
        assertEquals(0L, decoded["zero"])
        assertEquals(1L, decoded["one"])
        assertEquals(255L, decoded["byteMax"])
        assertEquals(65535L, decoded["shortMax"])
        assertEquals(0x7FFFFFFFL, decoded["intMax"])
        assertEquals(0x1E5A7FFFF7L, decoded["big"])
        assertEquals(-1L, decoded["negative"])
        assertEquals(1.5, decoded["ratio"])
        assertEquals(true, decoded["enabled"])
        assertEquals(false, decoded["disabled"])
        assertArrayEquals(key, decoded["key"] as ByteArray)
        assertArrayEquals(longData, decoded["longData"] as ByteArray)
        assertEquals((0 until 20).map { it.toLong() }, decoded["list"])
        assertEquals(listOf(listOf(1L, 2L), mapOf("inner" to "值")), decoded["nested"])
    }

    @Test
    fun `dict with more than fifteen keys uses the extended count`() {
        val map = (0 until 40).associate { "k$it" to it.toLong() }
        val decoded = PlistCodec.decode(PlistCodec.encode(map))
        assertEquals(40, decoded.size)
        assertEquals(39L, decoded["k39"])
    }

    @Test
    fun `non-binary input is not claimed by the binary decoder`() {
        assertFalse(Bplist00Decoder.isBinary("<?xml version=\"1.0\"?><plist/>".toByteArray()))
        assertFalse(Bplist00Decoder.isBinary(ByteArray(0)))
        assertTrue(Bplist00Decoder.isBinary(PlistCodec.encode(mapOf("a" to 1L))))
    }

    // ─── Hand-built markers ──────────────────────────────────────────────────

    @Test
    fun `int markers of every width decode`() {
        val b = BinaryBuilder()
        val root = b.dict(
            "i1" to b.raw(byteArrayOf(0x10, 0x2A)),               // 42
            "i2" to b.raw(byteArrayOf(0x11, 0x01, 0x00)),         // 256
            "i4" to b.raw(byteArrayOf(0x12, 0x00, 0x01, 0x00, 0x00)), // 65536
            "i8" to b.raw(byteArrayOf(0x13) + ByteArray(8) { 0xFF.toByte() }) // -1
        )
        val decoded = PlistCodec.decode(b.finish(root)) as Map<*, *>
        assertEquals(42L, decoded["i1"])
        assertEquals(256L, decoded["i2"])
        assertEquals(65536L, decoded["i4"])
        assertEquals(-1L, decoded["i8"])
    }

    @Test
    fun `real float, date, uid and fill markers decode`() {
        val dateBits = java.lang.Double.doubleToLongBits(1234.5)
        val b = BinaryBuilder()
        val root = b.dict(
            "f32" to b.raw(byteArrayOf(0x22, 0x40, 0x60, 0x00, 0x00)),       // 3.5f
            "f64" to b.raw(byteArrayOf(0x23) + bigEndian(java.lang.Double.doubleToLongBits(2.25), 8)),
            "date" to b.raw(byteArrayOf(0x33) + bigEndian(dateBits, 8)),
            "uid" to b.raw(byteArrayOf(0x80.toByte(), 0x2A)),                // 42
            "uid16" to b.raw(byteArrayOf(0x81.toByte(), 0x01, 0x00)),        // 256
            "fill" to b.raw(byteArrayOf(0x0F))
        )
        val decoded = PlistCodec.decode(b.finish(root)) as Map<*, *>
        assertEquals(3.5, decoded["f32"])
        assertEquals(2.25, decoded["f64"])
        assertEquals(1234.5, decoded["date"])
        assertEquals(42L, decoded["uid"])
        assertEquals(256L, decoded["uid16"])
        assertNull(decoded["fill"])
    }

    @Test
    fun `extended length string, data and set decode`() {
        val text = "0123456789abcdefghij"   // 20 chars -> 0x5F + int 20
        val asciiBytes = text.toByteArray(Charsets.US_ASCII)
        val b = BinaryBuilder()
        val str = b.raw(byteArrayOf(0x5F.toByte(), 0x10, asciiBytes.size.toByte()) + asciiBytes)
        val data = b.raw(byteArrayOf(0x4F.toByte(), 0x10, 0x11) + ByteArray(17) { it.toByte() })
        val member = b.raw(byteArrayOf(0x51, 'x'.code.toByte()))
        val set = b.raw(byteArrayOf(0xC1.toByte(), member.toByte()))
        val root = b.dict("s" to str, "d" to data, "set" to set)

        val decoded = PlistCodec.decode(b.finish(root)) as Map<*, *>
        assertEquals(text, decoded["s"])
        assertArrayEquals(ByteArray(17) { it.toByte() }, decoded["d"] as ByteArray)
        assertEquals(listOf("x"), decoded["set"])
    }

    @Test
    fun `binary plist root that is not a dictionary is refused`() {
        val b = BinaryBuilder()
        val root = b.raw(byteArrayOf(0x51, 'x'.code.toByte()))
        assertThrows(IllegalArgumentException::class.java) { PlistCodec.decode(b.finish(root)) }
    }

    // ─── Malformed input is refused with IllegalArgumentException ───────────

    @Test
    fun `truncated trailer is refused`() {
        assertThrows(IllegalArgumentException::class.java) {
            Bplist00Decoder.decode("bplist00".toByteArray() + ByteArray(10))
        }
        assertThrows(IllegalArgumentException::class.java) {
            Bplist00Decoder.decode("not-a-plist-at-all-and-long-enough-000000000000".toByteArray())
        }
    }

    @Test
    fun `reference cycle is refused`() {
        val b = BinaryBuilder()
        // Object 0 is a dict {"k": <self>}; the key object is added after the ref is known.
        val dictIndex = b.reserve()
        val key = b.raw(byteArrayOf(0x51, 'k'.code.toByte()))
        b.place(dictIndex, byteArrayOf(0xD1.toByte(), key.toByte(), dictIndex.toByte()))
        assertThrows(IllegalArgumentException::class.java) { PlistCodec.decode(b.finish(dictIndex)) }
    }

    @Test
    fun `deeply nested arrays are refused without a StackOverflowError`() {
        val b = BinaryBuilder()
        // 200 nested single-element arrays ending in an empty string.
        val indices = IntArray(200) { b.reserve() }
        val tail = b.raw(byteArrayOf(0x50))
        for (i in 0 until 199) b.place(indices[i], byteArrayOf(0xA1.toByte(), indices[i + 1].toByte()))
        b.place(indices[199], byteArrayOf(0xA1.toByte(), tail.toByte()))
        val failure = runCatching { PlistCodec.decode(b.finish(indices[0])) }.exceptionOrNull()
        assertTrue("expected IllegalArgumentException but got $failure", failure is IllegalArgumentException)
    }

    @Test
    fun `out of range offsets and counts are refused`() {
        // Bad root reference in the trailer.
        val b = BinaryBuilder()
        val root = b.raw(byteArrayOf(0x50))
        val valid = b.finish(root)
        val badRoot = valid.copyOf()
        badRoot[valid.size - 32 + 16] = 9   // topObject = 9 with only 1 object
        assertThrows(IllegalArgumentException::class.java) { PlistCodec.decode(badRoot) }

        // Bad offset table location.
        val badTable = valid.copyOf()
        badTable[valid.size - 32 + 24] = 0x7F
        assertThrows(IllegalArgumentException::class.java) { PlistCodec.decode(badTable) }

        // Zero objectRefSize.
        val zeroRef = valid.copyOf()
        zeroRef[valid.size - 32 + 7] = 0
        assertThrows(IllegalArgumentException::class.java) { PlistCodec.decode(zeroRef) }
    }

    @Test
    fun `object length pointing past the offset table is refused`() {
        val b = BinaryBuilder()
        // 0x5F extended length 200 but only a few bytes follow.
        val str = b.raw(byteArrayOf(0x5F.toByte(), 0x10, 0xC8.toByte(), 'a'.code.toByte()))
        val root = b.dict("s" to str)
        assertThrows(IllegalArgumentException::class.java) { PlistCodec.decode(b.finish(root)) }
    }

    @Test
    fun `non-string dictionary key is refused`() {
        val b = BinaryBuilder()
        val key = b.raw(byteArrayOf(0x10, 0x01))   // int key 1
        val value = b.raw(byteArrayOf(0x50))
        val root = b.raw(byteArrayOf(0xD1.toByte(), key.toByte(), value.toByte()))
        assertThrows(IllegalArgumentException::class.java) { PlistCodec.decode(b.finish(root)) }
    }

    @Test
    fun `unsupported marker is refused`() {
        val b = BinaryBuilder()
        val root = b.raw(byteArrayOf(0x70))
        assertThrows(IllegalArgumentException::class.java) { PlistCodec.decode(b.finish(root)) }
    }

    // ─── Test builder ────────────────────────────────────────────────────────

    /** Builds minimal hand-crafted binary plists (1-byte refs, 4-byte offsets). */
    private class BinaryBuilder {
        private val body = ByteArrayOutputStream()
        private val offsets = ArrayList<Int>()   // -1 = reserved, filled by place()

        init {
            body.write("bplist00".toByteArray(Charsets.US_ASCII))
        }

        /** Appends [bytes] as a new object and returns its index. */
        fun raw(bytes: ByteArray): Int {
            offsets += body.size()
            body.write(bytes)
            return offsets.size - 1
        }

        /** Reserves an index whose bytes are written later with [place]. */
        fun reserve(): Int {
            offsets += -1
            return offsets.size - 1
        }

        /** Writes the bytes of a reserved object. */
        fun place(index: Int, bytes: ByteArray) {
            require(offsets[index] == -1) { "object $index is not reserved" }
            offsets[index] = body.size()
            body.write(bytes)
        }

        /** Builds a dictionary object from key/value object indices. */
        fun dict(vararg pairs: Pair<String, Int>): Int {
            val keyIndices = pairs.map { (k, _) ->
                val bytes = k.toByteArray(Charsets.US_ASCII)
                if (bytes.size < 15) raw(byteArrayOf((0x50 or bytes.size).toByte()) + bytes)
                else raw(byteArrayOf(0x5F.toByte(), 0x10, bytes.size.toByte()) + bytes)
            }
            val header = if (pairs.size < 15) byteArrayOf((0xD0 or pairs.size).toByte())
            else byteArrayOf(0xDF.toByte(), 0x10, pairs.size.toByte())
            val refs = keyIndices.map { it.toByte() } + pairs.map { it.second.toByte() }
            return raw(header + refs)
        }

        /** Serialises objects + offset table + trailer. */
        fun finish(rootIndex: Int): ByteArray {
            val objects = body.toByteArray()
            val tableStart = objects.size
            val out = ByteArrayOutputStream()
            out.write(objects)
            for (offset in offsets) {
                require(offset >= 0) { "an object was reserved but never placed" }
                out.write(bigEndian(offset.toLong(), 4))
            }
            out.write(ByteArray(6))                       // unused + sort version
            out.write(4)                                  // offsetIntSize
            out.write(1)                                  // objectRefSize
            out.write(bigEndian(offsets.size.toLong(), 8))
            out.write(bigEndian(rootIndex.toLong(), 8))
            out.write(bigEndian(tableStart.toLong(), 8))
            return out.toByteArray()
        }
    }
}

/** Writes [value] as [size] big-endian bytes. */
private fun bigEndian(value: Long, size: Int): ByteArray =
    ByteArray(size) { i -> ((value ushr (8 * (size - 1 - i))) and 0xFF).toByte() }
