package com.phairplay.airplay

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.InetAddress

/**
 * T-14: DNS-SD wire format for the supplementary AirPlay responder ([AirPlayMdnsResponder]).
 *
 * WHY: Android's [android.net.nsd.NsdManager] (mdnsd) only answers on the interface it treats
 * as the device's network. When a TV box has Ethernet and Wi-Fi up at the same time, senders
 * on the other segment never see the AirPlay/RAOP services. This class builds the same records
 * (PTR/SRV/TXT/A) for one specific interface IP so the responder can announce them there too.
 *
 * Pure JVM code (no Android types) so the packet bytes and query matching are unit-tested.
 * Record order follows CastMdnsPacket: PTR, TXT, SRV per service, host A record last.
 * The A record is written WITHOUT the cache-flush bit: the same host name is also answered
 * by mdnsd on the primary interface, and flushing would make the two answers evict each other.
 */
internal class AirPlayMdnsPacket(
    ip: String,
    airPlayInstance: String,
    raopInstance: String,
    private val airPlayTxt: Map<String, String>,
    private val raopTxt: Map<String, String>,
    private val port: Int = AirPlayMdnsSpec.PORT,
    host: String = AirPlayMdnsSpec.HOST
) {
    data class Query(val id: Int, val legacyQuestions: ByteArray, val unicast: Boolean)

    val airPlayService = "${AirPlayMdnsSpec.SERVICE_AIRPLAY}.local."
    val raopService = "${AirPlayMdnsSpec.SERVICE_RAOP}.local."
    val metaService = "${AirPlayMdnsSpec.SERVICES_META}.local."
    val airPlayFqdn = "$airPlayInstance.$airPlayService"
    val raopFqdn = "$raopInstance.$raopService"
    val hostFqdn = if (host.endsWith(".")) host else "$host."

    private val address: ByteArray = InetAddress.getByName(ip).address.also { require(it.size == 4) }
    private val relevant = setOf(
        airPlayService, raopService, metaService, airPlayFqdn, raopFqdn, hostFqdn
    ).mapTo(HashSet()) { it.trimEnd('.').lowercase() }

    /** Returns the parsed query when it asks for one of our records, or null to stay silent. */
    fun query(data: ByteArray, sourcePort: Int): Query? = runCatching {
        require(data.size >= 12)
        fun word(at: Int) = ((data[at].toInt() and 255) shl 8) or (data[at + 1].toInt() and 255)
        if (word(2) and 0x8000 != 0) return null          // a response, not a query
        val questions = word(4)
        require(questions in 1..32)
        var position = 12
        var matched = false
        var unicast = sourcePort != 5353
        repeat(questions) {
            val (name, end) = readName(data, position)
            position = end
            require(position + 4 <= data.size)
            val type = word(position)
            val queryClass = word(position + 2)
            position += 4
            if (queryClass and 0x7fff == 1 && name.trimEnd('.').lowercase() in relevant &&
                type in setOf(1, 12, 16, 33, 255)
            ) {
                matched = true
                if (queryClass and 0x8000 != 0) unicast = true
            }
        }
        if (!matched) return null
        // Legacy unicast (source port != 5353) must echo the question section and its id.
        val echoed = if (sourcePort != 5353) ByteArrayOutputStream().apply {
            var at = 12
            repeat(questions) {
                val (name, end) = readName(data, at)
                write(dnsName(name)); write(data, end, 4); at = end + 4
            }
        }.toByteArray() else byteArrayOf()
        Query(if (sourcePort != 5353) word(0) else 0, echoed, unicast)
    }.getOrNull()

    /** Builds the full answer set (both services + host address) for [ttl] seconds. */
    fun response(ttl: Int = 120, query: Query? = null): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeShort(query?.id ?: 0)
        out.writeShort(0x8400)                             // QR=1, AA=1
        val questions = query?.legacyQuestions ?: byteArrayOf()
        var questionCount = 0
        var offset = 0
        while (offset < questions.size) { offset = readName(questions, offset).second + 4; questionCount++ }
        out.writeShort(questionCount)
        out.writeShort(RECORD_COUNT)
        out.writeShort(0); out.writeShort(0)
        out.write(questions)
        val legacy = questions.isNotEmpty()

        fun record(owner: String, type: Int, unique: Boolean, data: ByteArray) {
            out.write(dnsName(owner)); out.writeShort(type)
            out.writeShort(if (unique && !legacy) 0x8001 else 1)
            out.writeInt(ttl); out.writeShort(data.size); out.write(data)
        }

        record(airPlayService, TYPE_PTR, false, dnsName(airPlayFqdn))
        record(raopService, TYPE_PTR, false, dnsName(raopFqdn))
        record(metaService, TYPE_PTR, false, dnsName(airPlayService))
        record(metaService, TYPE_PTR, false, dnsName(raopService))
        record(airPlayFqdn, TYPE_TXT, true, txtData(airPlayTxt))
        record(raopFqdn, TYPE_TXT, true, txtData(raopTxt))
        record(airPlayFqdn, TYPE_SRV, true, srvData())
        record(raopFqdn, TYPE_SRV, true, srvData())
        record(hostFqdn, TYPE_A, false, address)
        return bytes.toByteArray()
    }

    private fun txtData(txt: Map<String, String>): ByteArray = ByteArrayOutputStream().apply {
        txt.forEach { (key, value) ->
            val item = "$key=$value".toByteArray(Charsets.UTF_8)
            require(item.size <= 255)
            write(item.size); write(item)
        }
    }.toByteArray()

    private fun srvData(): ByteArray = ByteArrayOutputStream().apply {
        DataOutputStream(this).apply {
            writeShort(0); writeShort(0); writeShort(port); write(dnsName(hostFqdn))
        }
    }.toByteArray()

    private fun dnsName(value: String): ByteArray = ByteArrayOutputStream().apply {
        value.trimEnd('.').split('.').forEach {
            val label = it.toByteArray(Charsets.UTF_8)
            require(label.size in 1..63)
            write(label.size); write(label)
        }
        write(0)
    }.toByteArray()

    private fun readName(data: ByteArray, start: Int): Pair<String, Int> {
        var position = start
        var end = -1
        val labels = mutableListOf<String>()
        val visited = mutableSetOf<Int>()
        repeat(128) {
            require(position in data.indices && visited.add(position))
            val length = data[position].toInt() and 255
            if (length == 0) return labels.joinToString(".", postfix = ".") to if (end < 0) position + 1 else end
            if (length and 0xc0 == 0xc0) {
                require(position + 1 < data.size)
                if (end < 0) end = position + 2
                position = ((length and 63) shl 8) or (data[position + 1].toInt() and 255)
            } else {
                require(length in 1..63 && position + 1 + length <= data.size)
                labels.add(data.copyOfRange(position + 1, position + 1 + length).toString(Charsets.UTF_8))
                position += length + 1
            }
        }
        error("DNS name too long")
    }

    companion object {
        private const val TYPE_A = 1
        private const val TYPE_PTR = 12
        private const val TYPE_TXT = 16
        private const val TYPE_SRV = 33
        private const val RECORD_COUNT = 9
    }
}
