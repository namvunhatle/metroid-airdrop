package com.namvunhatle.metroidairdrop

import java.net.InetAddress

enum class DeviceKind { MAC, IPHONE, IPAD, OTHER }

/** A nearby AirDrop receiver. Identity is the display name (the service id Apple devices advertise rotates on every discovery). */
data class Peer(
    val key: String,
    val name: String,
    val model: String?,
    val mac: String?,
    val rssi: Int?,
    val serviceId: String?,
    val viaAirDrop: Boolean,
    val lastSeen: Long = 0,
) {
    val title: String get() = name.ifBlank { "Apple device" }
    val kind: DeviceKind
        get() {
            val m = "${model.orEmpty()} $name".lowercase()
            return when {
                "iphone" in m -> DeviceKind.IPHONE
                "ipad" in m -> DeviceKind.IPAD
                "mac" in m || "imac" in m -> DeviceKind.MAC
                else -> DeviceKind.OTHER
            }
        }
    val subtitle: String
        get() = listOfNotNull(model?.takeIf { it.isNotBlank() }, rssi?.let { signalLabel(it) }).joinToString("  ·  ")

    companion object {
        fun signalLabel(rssi: Int) = when { rssi >= -50 -> "Very close"; rssi >= -65 -> "Close"; rssi >= -80 -> "Nearby"; else -> "Far" }
        fun keyFor(name: String, mac: String?): String =
            name.lowercase().replace('\u2019', '\'').replace('\u2018', '\'').trim().ifBlank { mac ?: "?" }
    }
}

data class Incoming(
    val sender: String,
    val model: String?,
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

    /** Last `peers:` line printed by `owly standalone` (AWDL-level only: names there are service uuids, so only mac/rssi are used). */
    fun awdlPeers(line: String): List<Peer> =
        peerRe.findAll(line).map {
            Peer(key = it.groupValues[1], name = "", model = null, mac = it.groupValues[1], rssi = it.groupValues[4].toIntOrNull(), serviceId = null, viaAirDrop = false)
        }.toList()

    private val quotedRe = Regex("\"([^\"]+)\"")
    private val svcRe = Regex("(?<![0-9a-fA-F:])([0-9a-f]{12})(?![0-9a-fA-F:])")
    private val modelRe = Regex("(iPhone|iPad|iPod|MacBook(?: Pro| Air)?|Mac mini|Mac Studio|Mac Pro|iMac|Mac)[^\"]*", RegexOption.IGNORE_CASE)

    /**
     * Lines printed by `owly browse`. A device line looks like `<service id> "<name>" [fe80::…]:port …`
     * (optionally followed by `("<model>")`). Everything else is owly chatter and is ignored.
     */
    fun browse(lines: List<String>): List<Peer> {
        val out = linkedMapOf<String, Peer>()
        for (raw in lines) {
            val line = ansi.replace(raw, "").trim()
            if (line.isBlank() || noise.containsMatchIn(line)) continue
            val explicitMac = macRe.find(line)?.groupValues?.get(1)?.lowercase()
            val ll = llRe.find(line)?.groupValues?.get(1)
            val mac = explicitMac ?: ll?.let { eui64(it) }
            val quotes = quotedRe.findAll(line).map { it.groupValues[1] }.toList()
            val some = Regex("""name=Some\("([^"]*)"\)""").find(line)?.groupValues?.get(1)
            if (mac == null && ll == null && quotes.isEmpty() && some == null) continue
            val name = some ?: quotes.firstOrNull() ?: line.replace(llRe, "").replace(macRe, "").replace(svcRe, "").replace(Regex("flags=0x[0-9a-fA-F]+"), "").replace(Regex("\\s+"), " ").trim(' ', '-', ':', '[', ']')
            val model = quotes.drop(1).firstOrNull() ?: modelRe.find(line.replace(name, ""))?.value?.trim()
            val svc = svcRe.find(line)?.groupValues?.get(1)
            val key = Peer.keyFor(name, mac)
            out[key] = Peer(key, name, model, mac, null, svc, true)
        }
        return out.values.toList()
    }

    fun merge(browsed: List<Peer>, awdl: List<Peer>): List<Peer> =
        browsed.map { b -> awdl.firstOrNull { it.mac != null && it.mac == b.mac }?.let { b.copy(rssi = it.rssi ?: b.rssi) } ?: b }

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
        val q = quotedRe.findAll(header.substringBefore("wants to send:")).map { it.groupValues[1] }.toList()
        val sender = q.firstOrNull() ?: header.substringBefore("wants to send:").trim().trim('"', ' ').ifBlank { "Unknown" }
        return Incoming(sender, q.getOrNull(1), files, total, prompt, key = header + files.joinToString("|"))
    }
}
