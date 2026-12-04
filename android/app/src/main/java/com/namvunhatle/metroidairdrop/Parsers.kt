package com.namvunhatle.metroidairdrop

import java.net.InetAddress

data class Peer(
    val id: String,
    val name: String,
    val mac: String?,
    val rssi: Int?,
    val viaAirDrop: Boolean,
) {
    val title: String get() = name.ifBlank { "Unnamed device" }
    val subtitle: String
        get() = listOfNotNull(rssi?.let { "$it dBm" }, mac, if (!viaAirDrop) "AWDL only" else null).joinToString("  ·  ")
}

data class Incoming(
    val sender: String,
    val files: List<String>,
    val totalBytes: Long,
    val needsAnswer: Boolean,
    val key: String,
)

object Parsers {
    private val peerRe = Regex("""([0-9a-f]{2}(?::[0-9a-f]{2}){5}) \((fe80::[^,%)]*)%[^,)]*, name="([^"]*)", rssi=(?:Some\((-?\d+)\)|None)\)""")
    private val macRe = Regex("([0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5})")
    private val llRe = Regex("""\[?(fe80::[0-9a-fA-F:]+)(?:%[^\]\s:]+)?\]?(?::\d+)?""", RegexOption.IGNORE_CASE)
    private val noise = Regex("^(trying AWDL peer|using fixed-channel|waiting for|no AirDrop|looking for|owly:)", RegexOption.IGNORE_CASE)
    private val ansi = Regex("\u001B\\[[0-9;]*m")

    /** Last `peers:` line printed by `owly standalone`. */
    fun awdlPeers(line: String): List<Peer> =
        peerRe.findAll(line).map {
            Peer(
                id = it.groupValues[1],
                name = it.groupValues[3],
                mac = it.groupValues[1],
                rssi = it.groupValues[4].toIntOrNull(),
                viaAirDrop = false,
            )
        }.toList()

    /** Lines printed by `owly browse`: "<Name>  [fe80::…]:port flags=0x…" or "name=Some(\"X\") mac=…" variants. */
    fun browse(lines: List<String>): List<Peer> {
        val out = linkedMapOf<String, Peer>()
        for (raw in lines) {
            val line = ansi.replace(raw, "").trim()
            if (line.isBlank() || noise.containsMatchIn(line)) continue
            val explicitMac = macRe.find(line)?.groupValues?.get(1)?.lowercase()
            val ll = llRe.find(line)?.groupValues?.get(1)
            val mac = explicitMac ?: ll?.let { eui64(it) }
            val quoted = Regex("""name=Some\("([^"]*)"\)""").find(line)?.groupValues?.get(1)
            val cleaned = line
                .replace(llRe, "")
                .replace(Regex("flags=0x[0-9a-fA-F]+", RegexOption.IGNORE_CASE), "")
                .replace(macRe, "")
                .substringBefore('\t')
                .replace(Regex("\\s+"), " ")
                .trim(' ', '\t', '-', '(', ')', ':', '[', ']')
            val name = quoted ?: cleaned.ifBlank { mac ?: line }
            val key = mac ?: name
            out[key] = Peer(key, name, mac, null, true)
        }
        return out.values.toList()
    }

    fun merge(browsed: List<Peer>, awdl: List<Peer>): List<Peer> {
        val m = linkedMapOf<String, Peer>()
        browsed.forEach { m[it.mac ?: it.id] = it }
        for (p in awdl) {
            val e = m[p.mac]
            if (e != null) m[p.mac!!] = e.copy(rssi = p.rssi ?: e.rssi)
        }
        return m.values.toList()
    }

    /** IPv6 EUI-64 link-local -> MAC (fe80::1c57:dcff:fee0:54d7 -> 1e:57:dc:e0:54:d7). */
    fun eui64(addr: String): String? = runCatching {
        val b = InetAddress.getByName(addr).address
        if (b.size != 16 || (b[11].toInt() and 0xff) != 0xff || (b[12].toInt() and 0xff) != 0xfe) return null
        "%02x:%02x:%02x:%02x:%02x:%02x".format(
            (b[8].toInt() and 0xff) xor 0x02, b[9].toInt() and 0xff, b[10].toInt() and 0xff,
            b[13].toInt() and 0xff, b[14].toInt() and 0xff, b[15].toInt() and 0xff,
        )
    }.getOrNull()

    private val terminal = Regex("(delivered|declined|the request was withdrawn|timed out|transfer failed|failed)", RegexOption.IGNORE_CASE)
    private val promptRe = Regex("""accept\?\s*\[[yn]/[yn]\]""", RegexOption.IGNORE_CASE)
    private val bytesRe = Regex("""(\d+) bytes""")

    /**
     * Interprets the tail of `owly receive` output:
     *   "Alice" ("MacBook Pro") wants to send:
     *     "file.jpg" public.jpeg 123 bytes
     *   accept? [y/N]
     * Returns the pending/active offer, or null if the last offer already finished.
     */
    fun incoming(log: String): Incoming? {
        val lines = ansi.replace(log, "").replace("\r", "").split('\n')
        val idx = lines.indexOfLast { it.contains("wants to send:", ignoreCase = true) }
        if (idx < 0) return null
        val header = lines[idx]
        val after = lines.drop(idx + 1)
        val files = mutableListOf<String>()
        var total = 0L
        var prompt = false
        for (l in after) {
            if (promptRe.containsMatchIn(l)) { prompt = true; continue }
            if (terminal.containsMatchIn(l)) return null
            val t = l.trim()
            if (t.startsWith("\"")) {
                files += t.substringAfter('"').substringBefore('"')
                bytesRe.find(t)?.let { total += it.groupValues[1].toLong() }
            } else if (t.startsWith("/")) {
                return null // path of the saved file: transfer finished
            }
        }
        val sender = header.substringBefore("wants to send:").trim().trim('"', ' ').ifBlank { "Unknown" }
        return Incoming(sender, files, total, prompt, key = header + files.joinToString("|"))
    }
}
