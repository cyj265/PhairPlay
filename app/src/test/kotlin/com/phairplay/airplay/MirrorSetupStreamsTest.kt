package com.phairplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MirrorSetupStreamsTest — a failing stream must be isolated from the rest of the SETUP answer
 * (upstream ec0b20c, #25): the mirror keeps its picture when the audio server cannot start.
 */
class MirrorSetupStreamsTest {

    private fun streams(vararg types: Long): List<Map<String, Any?>> =
        types.map { mapOf("type" to it) }

    private fun answer(
        requested: List<*>,
        audioEnabled: Boolean = true,
        video: (Long) -> Int = { 7100 },
        audio: (Int, Int, Int, Int) -> Pair<Int, Int> = { _, _, _, _ -> 7200 to 7201 },
        buffered: () -> Int = { 7300 },
        active: MutableSet<Int> = mutableSetOf()
    ): Pair<MirrorSetupStreams, List<Map<String, Any?>>> {
        val s = MirrorSetupStreams(audioEnabled, active, video, audio, buffered)
        return s to s.answer(requested)
    }

    @Test
    fun `both streams started are both answered`() {
        val active = mutableSetOf<Int>()
        val (s, res) = answer(streams(110, 96), active = active)
        assertEquals(2, res.size)
        assertEquals(7100L, res[0]["dataPort"])
        assertEquals(7200L, res[1]["dataPort"])
        assertEquals(7201L, res[1]["controlPort"])
        assertEquals(setOf(110, 96), active)
        assertFalse(s.anyFailed)
        assertFalse(s.reject(res.size))
    }

    @Test
    fun `audio throwing keeps the video stream in the answer`() {
        val active = mutableSetOf<Int>()
        val (s, res) = answer(streams(110, 96), audio = { _, _, _, _ -> error("bind failed") }, active = active)
        assertEquals(1, res.size)
        assertEquals(110L, res[0]["type"])
        assertEquals(setOf(110), active)
        assertTrue(s.anyFailed)
        assertFalse("one working stream must not reject the SETUP", s.reject(res.size))
    }

    @Test
    fun `audio reporting port zero is treated as failure`() {
        val (s, res) = answer(streams(110, 96), audio = { _, _, _, _ -> 0 to 0 })
        assertEquals(1, res.size)
        assertEquals(110L, res[0]["type"])
        assertTrue(s.anyFailed)
    }

    @Test
    fun `video throwing keeps the audio stream in the answer`() {
        val active = mutableSetOf<Int>()
        val (s, res) = answer(streams(110, 96), video = { error("no video") }, active = active)
        assertEquals(1, res.size)
        assertEquals(96L, res[0]["type"])
        assertEquals(setOf(96), active)
        assertTrue(s.anyFailed)
        assertFalse(s.reject(res.size))
    }

    @Test
    fun `no requested stream started rejects the SETUP`() {
        val (s, res) = answer(
            streams(110, 96),
            video = { 0 },
            audio = { _, _, _, _ -> error("no audio") }
        )
        assertTrue(res.isEmpty())
        assertTrue(s.anyFailed)
        assertTrue(s.reject(res.size))
    }

    @Test
    fun `audio disabled in settings is not a failure`() {
        val active = mutableSetOf<Int>()
        val (s, res) = answer(streams(110, 96), audioEnabled = false, active = active)
        assertEquals(1, res.size)
        assertEquals(110L, res[0]["type"])
        assertFalse(s.anyFailed)
        assertFalse("ignored audio must keep the 200 answer", s.reject(res.size))
    }

    @Test
    fun `buffered audio failure is isolated too`() {
        val (s, res) = answer(streams(110, 103), buffered = { error("no buffered") })
        assertEquals(1, res.size)
        assertEquals(110L, res[0]["type"])
        assertTrue(s.anyFailed)
        assertFalse(s.reject(res.size))
    }

    @Test
    fun `unknown stream types are ignored without failing`() {
        val active = mutableSetOf<Int>()
        val (s, res) = answer(listOf(mapOf("type" to 999L), mapOf("type" to 110L)), active = active)
        assertEquals(1, res.size)
        assertEquals(110L, res[0]["type"])
        assertFalse(s.anyFailed)
    }

    @Test
    fun `non-map entries are skipped`() {
        val active = mutableSetOf<Int>()
        val (s, res) = answer(listOf("garbage", mapOf("type" to 110L)), active = active)
        assertEquals(1, res.size)
        assertFalse(s.anyFailed)
        assertNull(res.getOrNull(1))
    }
}
