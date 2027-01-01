package com.phairplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * T-14 tests for the supplementary mDNS responder's wire format and interface selection.
 * Pure JVM — no Android runtime, no sockets.
 */
class AirPlayMdnsPacketTest {

    private val airTxt = linkedMapOf("deviceid" to "4a:3a:04:a7:fb:80", "features" to "0x527FFFF7", "pw" to "0")
    private val raopTxt = linkedMapOf("cn" to "0,1,3", "ch" to "2", "pw" to "false")

    private fun packet(ip: String = "192.168.10.12") = AirPlayMdnsPacket(
        ip = ip,
        airPlayInstance = "客厅电视盒子 (AirPlay)",
        raopInstance = "4A3A04A7FB80@客厅电视盒子 (AirPlay)",
        airPlayTxt = airTxt,
        raopTxt = raopTxt
    )

    private data class Rec(val name: String, val type: Int, val cls: Int, val ttl: Int, val rdata: ByteArray)

    private fun readName(data: ByteArray, start: Int): Pair<String, Int> {
        var pos = start
        var end = -1
        val labels = mutableListOf<String>()
        while (true) {
            val len = data[pos].toInt() and 255
            if (len == 0) return labels.joinToString(".") to (if (end < 0) pos + 1 else end)
            if (len and 0xc0 == 0xc0) {
                if (end < 0) end = pos + 2
                pos = ((len and 63) shl 8) or (data[pos + 1].toInt() and 255)
            } else {
                labels.add(String(data, pos + 1, len, Charsets.UTF_8))
                pos += len + 1
            }
        }
    }

    private fun parse(data: ByteArray): Triple<Int, Int, List<Rec>> {
        fun u16(at: Int) = ((data[at].toInt() and 255) shl 8) or (data[at + 1].toInt() and 255)
        val id = u16(0)
        val qd = u16(4)
        val an = u16(6)
        var pos = 12
        repeat(qd) { pos = readName(data, pos).second + 4 }
        val recs = mutableListOf<Rec>()
        repeat(an) {
            val (name, afterName) = readName(data, pos)
            val type = u16(afterName)
            val cls = u16(afterName + 2)
            val ttl = ((u16(afterName + 4)) shl 16) or u16(afterName + 6)
            val len = u16(afterName + 8)
            recs.add(Rec(name, type, cls, ttl, data.copyOfRange(afterName + 10, afterName + 10 + len)))
            pos = afterName + 10 + len
        }
        return Triple(id, an, recs)
    }

    private fun txtOf(rec: Rec): Map<String, String> {
        val out = linkedMapOf<String, String>()
        var i = 0
        while (i < rec.rdata.size) {
            val len = rec.rdata[i].toInt() and 255
            val item = String(rec.rdata, i + 1, len, Charsets.UTF_8)
            val k = item.substringBefore("=")
            out[k] = item.substringAfter("=")
            i += 1 + len
        }
        return out
    }

    private fun query(name: String, type: Int, qclass: Int = 1, id: Int = 0x1234): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v shr 8); out.write(v and 255) }
        u16(id); u16(0); u16(1); u16(0); u16(0); u16(0)
        name.trimEnd('.').split('.').forEach { label ->
            val b = label.toByteArray(Charsets.UTF_8); out.write(b.size); out.write(b)
        }
        out.write(0); u16(type); u16(qclass)
        return out.toByteArray()
    }

    @Test
    fun `response carries both services and the interface address`() {
        val (id, count, recs) = parse(packet().response())
        assertEquals(0, id)
        assertEquals(9, count)
        val ptrs = recs.filter { it.type == 12 }
        assertTrue(ptrs.any { it.name == "_airplay._tcp.local" && String(it.rdata, Charsets.UTF_8).contains("AirPlay") })
        assertTrue(ptrs.any { it.name == "_raop._tcp.local" && String(it.rdata, Charsets.UTF_8).contains("RAOP") || it.name == "_raop._tcp.local" })
        assertTrue(ptrs.any { it.name == "_services._dns-sd._udp.local" })
        val a = recs.single { it.type == 1 }
        assertEquals("Android.local", a.name)
        assertEquals("192.168.10.12", a.rdata.joinToString(".") { (it.toInt() and 255).toString() })
        val srv = recs.filter { it.type == 33 }
        assertEquals(2, srv.size)
        srv.forEach { rec ->
            val port = ((rec.rdata[4].toInt() and 255) shl 8) or (rec.rdata[5].toInt() and 255)
            assertEquals(7000, port)
        }
        val txts = recs.filter { it.type == 16 }
        assertEquals(2, txts.size)
        val air = txts.first { it.name.contains("(AirPlay)") && !it.name.startsWith("4A3A") }
        assertEquals("4a:3a:04:a7:fb:80", txtOf(air)["deviceid"])
        val raop = txts.first { it.name.startsWith("4A3A04A7FB80@") }
        assertEquals("2", txtOf(raop)["ch"])
    }

    @Test
    fun `a record is not cache-flushed so it coexists with mdnsd on the primary interface`() {
        val (_, _, recs) = parse(packet().response())
        val a = recs.single { it.type == 1 }
        assertEquals("class must be plain IN (no 0x8000 flush bit)", 1, a.cls)
        val srv = recs.first { it.type == 33 }
        assertEquals(0x8001, srv.cls)
    }

    @Test
    fun `goodbye response uses ttl zero`() {
        val (_, _, recs) = parse(packet().response(ttl = 0))
        assertTrue(recs.isNotEmpty())
        assertTrue(recs.all { it.ttl == 0 })
    }

    @Test
    fun `multicast query matches and answers without echoing the question`() {
        val q = packet().query(query("_airplay._tcp.local", 12), sourcePort = 5353)
        assertNotNull(q)
        assertFalse(q!!.unicast)
        val (id, count, recs) = parse(packet().response(query = q))
        assertEquals(0, id)
        assertEquals(9, count)
        assertEquals(0x8001, recs.first { it.type == 33 }.cls)
    }

    @Test
    fun `legacy unicast query from an ephemeral port echoes id and question`() {
        val raw = query("_raop._tcp.local", 12, id = 0x4321)
        val q = packet().query(raw, sourcePort = 51234)
        assertNotNull(q)
        assertTrue(q!!.unicast)
        val resp = packet().response(query = q)
        val (id, _, recs) = parse(resp)
        assertEquals(0x4321, id)
        // question section echoed: after the 12-byte header the first name is the question name
        assertEquals("_raop._tcp.local", readName(resp, 12).first)
        // legacy unicast answers must not carry cache-flush bits
        assertTrue(recs.all { it.cls == 1 })
    }

    @Test
    fun `question for another service or a response packet is ignored`() {
        assertNull(packet().query(query("_googlecast._tcp.local", 12), sourcePort = 5353))
        assertNull(packet().query(query("_airplay._tcp.local", 12).also { it[2] = 0x84.toByte() }, sourcePort = 5353))
    }

    @Test
    fun `instance and host questions are answered`() {
        assertNotNull(packet().query(query("客厅电视盒子 (AirPlay)._airplay._tcp.local", 33), 5353))
        assertNotNull(packet().query(query("Android.local", 1), 5353))
    }

    @Test
    fun `interface plan selects only the non-primary LAN interfaces`() {
        val candidates = listOf(
            "eth0" to "192.168.10.11",
            "wlan0" to "192.168.10.12",
            "p2p0" to "192.168.49.1",
            "rmnet0" to "10.1.2.3",
            "tun0" to "198.18.0.1",
            "docker0" to "172.17.0.1"
        )
        assertEquals(listOf("wlan0" to "192.168.10.12"), MdnsInterfacePlan.select("192.168.10.11", candidates))
        assertEquals(
            listOf("eth0" to "192.168.10.11", "wlan0" to "192.168.10.12"),
            MdnsInterfacePlan.select("192.168.10.99", candidates)
        )
        assertEquals(
            "no primary (NsdManager not advertising): cover every LAN interface",
            listOf("eth0" to "192.168.10.11", "wlan0" to "192.168.10.12"),
            MdnsInterfacePlan.select(null, candidates)
        )
    }
}
