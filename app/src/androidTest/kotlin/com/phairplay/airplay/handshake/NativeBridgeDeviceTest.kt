package com.phairplay.airplay.handshake

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Method

/**
 * NativeBridgeDeviceTest — on-device equivalence gate for the four JNI bridges backing
 * [FairPlay.nativePlayfairDecrypt] and [AlacDecoder.nativeInit/nativeDecode/nativeRelease].
 *
 * WHY on device: the JVM unit tests deliberately do not load native libraries, so none of the
 * four JNI entry points had regression coverage. Reflection is used to keep Kotlin sources
 * unchanged during the Rust migration. Run this test BEFORE replacing fairplay_jni.c to record
 * golden vectors from the legacy C implementation, then again AFTER the replacement to assert
 * byte-for-byte equivalence.
 *
 * Golden vectors are deterministic for arbitrary 164-byte key messages and 72-byte wrapped keys;
 * no real Apple capture is required for PlayFair equivalence. Real ALAC PCM golden frames remain
 * NOT RUN until a genuine sender is available (see docs/quality/EVIDENCE-MATRIX.md).
 */
@RunWith(AndroidJUnit4::class)
class NativeBridgeDeviceTest {
    companion object {
        private const val TAG = "NativeBridgeGolden"

        /**
         * Captured on p230 after zero-initialising sap_hash.c buffer3 and making the
         * PlayFair key-message vector use a legal mode byte (0..3) in km[12].
         * The previous vectors set km[12] to 135/238/85/188, which is an invalid mode;
         * decryptMessage then indexed message_key[4]/message_iv[4] out of bounds and the
         * output depended on stale stack bytes instead of the input.
         */
        private val GOLDEN: Map<String, String> = mapOf(
            "playfair_0" to "2fbd0a6862a43a045f408562ef6e4ae9",
            "playfair_1" to "0a12df568552aaffb23519be742bbd80",
            "playfair_2" to "9310df0f5e650dc4bcc52ec009f689ca",
            "playfair_3" to "43f4c0db7b79873da693ff4150ff5404",
        )

        private lateinit var playfairDecrypt: Method
        private lateinit var alacInit: Method
        private lateinit var alacDecode: Method
        private lateinit var alacRelease: Method

        @BeforeClass
        @JvmStatic
        fun loadLibraries() {
            System.loadLibrary("playfair")
            System.loadLibrary("alac")
            playfairDecrypt = FairPlay::class.java.declaredMethod(
                "nativePlayfairDecrypt", ByteArray::class.java, ByteArray::class.java
            )
            alacInit = AlacDecoder::class.java.declaredMethod("nativeInit", ByteArray::class.java)
            alacDecode = AlacDecoder::class.java.declaredMethod(
                "nativeDecode", java.lang.Long.TYPE, ByteArray::class.java,
                java.lang.Integer.TYPE, ByteArray::class.java
            )
            alacRelease = AlacDecoder::class.java.declaredMethod(
                "nativeRelease", java.lang.Long.TYPE
            )
        }

        private fun Class<*>.declaredMethod(name: String, vararg types: Class<*>): Method =
            getDeclaredMethod(name, *types).apply { isAccessible = true }

        private fun vector(index: Int): Pair<ByteArray, ByteArray> {
            val km = ByteArray(164) { i -> (i * (11 + index * 7) + 3 + index * 19).toByte() }
            val ct = ByteArray(72) { i -> (i * (17 + index * 5) + 7 + index * 23).toByte() }
            // Vector i exercises key-message mode i (0..3). decryptMessage reads the
            // mode from km[12]; anything outside 0..3 must be rejected by the bridge.
            km[12] = index.toByte()
            if (index == 3) {
                km[0] = 0x46; km[1] = 0x50; km[2] = 0x4c; km[3] = 0x59; km[4] = 0x03
            }
            return km to ct
        }

        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }

    @Test
    fun playfairGoldenVectorsAreByteIdentical() {
        for (i in 0..3) {
            val (km, ct) = vector(i)
            val out = requireNotNull(playfairDecrypt.invoke(FairPlay(), km, ct) as ByteArray?) {
                "playfair vector $i returned null"
            }
            assertEquals(16, out.size)
            val actual = hex(out)
            Log.i(TAG, "GOLDEN_PLAYFAIR_$i=$actual")
            val expected = GOLDEN["playfair_$i"]
            if (expected != null) assertEquals("playfair vector $i", expected, actual)
        }
    }

    @Test
    fun playfairRejectsInvalidModeByte() {
        val (km, ct) = vector(0)
        for (mode in intArrayOf(4, 0x7f, 0x87, 0xff)) {
            val bad = km.copyOf().also { it[12] = mode.toByte() }
            assertNull("mode=$mode must be rejected", playfairDecrypt.invoke(FairPlay(), bad, ct))
        }
    }

    @Test
    fun playfairRejectsShortAndNullInputs() {
        val (km, ct) = vector(0)
        assertNull(playfairDecrypt.invoke(FairPlay(), km.copyOf(163), ct))
        assertNull(playfairDecrypt.invoke(FairPlay(), km, ct.copyOf(71)))
        assertNull(playfairDecrypt.invoke(FairPlay(), null, ct))
        assertNull(playfairDecrypt.invoke(FairPlay(), km, null))
    }

    @Test
    fun alacInitAndDecodeBoundaries() {
        val cookie = AlacDecoder.buildMagicCookie(44100, 2, 352)
        AlacDecoder(44100, 2, 352).use { decoder ->
            assertEquals(0L, alacInit.invoke(decoder, ByteArray(0)) as Long)
            val badDepth = cookie.copyOf().also { it[5] = 24 }
            assertEquals(0L, alacInit.invoke(decoder, badDepth) as Long)
            assertEquals(-1, alacDecode.invoke(decoder, 0L, ByteArray(16), 16, ByteArray(4096)))
            alacRelease.invoke(decoder, 0L)

            val handle = alacInit.invoke(decoder, cookie) as Long
            assertTrue("valid cookie must init", handle != 0L)
            try {
                assertEquals(-1, alacDecode.invoke(decoder, handle, ByteArray(16), 17, ByteArray(4096)))
                assertEquals(-1, alacDecode.invoke(decoder, handle, ByteArray(16), 16, ByteArray(4)))
            } finally {
                alacRelease.invoke(decoder, handle)
            }
        }
    }
}
