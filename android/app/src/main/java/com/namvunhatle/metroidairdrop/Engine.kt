package com.namvunhatle.metroidairdrop

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

enum class ReceiveMode(val label: String) { OFF("Off"), ASK("Ask"), AUTO("Auto-accept") }

data class Compat(val checked: Boolean = false, val ok: Boolean = false, val kernel: String = "", val module: String = "", val message: String = "")
data class ReceivedFile(val name: String, val size: Long, val timeMs: Long)
data class SendUi(val phase: Phase = Phase.IDLE, val message: String = "", val progress: Float? = null, val elapsedS: Int = 0) {
    enum class Phase { IDLE, PREPARING, SENDING, DONE, FAILED }
}

data class UiState(
    val rootState: Boolean? = null,           // null = not asked yet
    val compat: Compat = Compat(),
    val modeOn: Boolean = false,
    val busy: String? = null,                 // "Turning AirDrop on…"
    val driver: String = "unknown",           // awdl | stock | none | unknown
    val mon: String = "absent",
    val tap: String = "absent",
    val owly: Boolean = false,
    val awdlPeers: List<Peer> = emptyList(),
    val rxMode: ReceiveMode = ReceiveMode.ASK,
    val autoMinutes: Int = 10,
    val autoLeftS: Int = 0,
    val deviceName: String = "",
    val incoming: Incoming? = null,
    val rxProgress: Float? = null,
    val received: List<ReceivedFile> = emptyList(),
    val nearby: List<Peer> = emptyList(),
    val scanning: Boolean = false,
    val scannedOnce: Boolean = false,
    val send: SendUi = SendUi(),
    val bleStatus: String = "",
    val error: String? = null,
    val log: List<String> = emptyList(),
)

/** Process-wide owner of everything root-related. UI, tile and service all talk to this. */
object Engine {
    private const val TAG = "Engine"
    const val BASE = "/data/local/tmp/metroid-airdrop"
    const val RECV_DIR = "/sdcard/Download/AirDrop"
    private const val SCRIPT = "$BASE/mode.sh"

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val opLock = Mutex()
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private var pollJob: Job? = null
    private var sendJob: Job? = null
    @Volatile private var sendProc: Process? = null
    private var autoUntil = 0L
    private var answeredKey: String? = null
    private var notifiedKey: String? = null
    private var lastReceivedCount = -1

    private val prefs get() = app.getSharedPreferences("metroid", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (this::app.isInitialized) return
        app = ctx.applicationContext
        val name = prefs.getString("name", null) ?: "Nothing Phone (3)"
        _state.update {
            it.copy(
                deviceName = name,
                rxMode = runCatching { ReceiveMode.valueOf(prefs.getString("rx", "ASK")!!) }.getOrDefault(ReceiveMode.ASK),
                autoMinutes = prefs.getInt("auto_min", 10),
            )
        }
        Notifier.ensureChannels(app)
        scope.launch { syncFromDevice() }
    }

    private fun log(msg: String) {
        Log.i(TAG, msg)
        val line = "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())} $msg"
        _state.update { it.copy(log = (it.log + line).takeLast(60)) }
    }

    // ---------------------------------------------------------------- settings

    fun setDeviceName(n: String) {
        val v = n.trim().take(40).ifBlank { "Nothing Phone (3)" }
        prefs.edit().putString("name", v).apply()
        _state.update { it.copy(deviceName = v) }
        // takes effect the next time AirDrop mode is switched on
    }

    fun setAutoMinutes(m: Int) {
        prefs.edit().putInt("auto_min", m).apply()
        _state.update { it.copy(autoMinutes = m) }
        if (_state.value.rxMode == ReceiveMode.AUTO && _state.value.modeOn) setReceiveMode(ReceiveMode.AUTO)
    }

    fun setReceiveMode(m: ReceiveMode) {
        prefs.edit().putString("rx", m.name).apply()
        _state.update { it.copy(rxMode = m, incoming = null, rxProgress = null) }
        if (_state.value.modeOn) scope.launch { opLock.withLock { applyReceiver() } }
    }

    private suspend fun applyReceiver() {
        val s = _state.value
        answeredKey = null
        when (s.rxMode) {
            ReceiveMode.OFF -> { script("rx-stop"); autoUntil = 0 }
            ReceiveMode.ASK -> { script("rx-start ask"); autoUntil = 0 }
            ReceiveMode.AUTO -> {
                autoUntil = System.currentTimeMillis() + s.autoMinutes * 60_000L
                script("rx-start auto")
            }
        }
        log("receiver: ${s.rxMode.label}")
    }

    // ---------------------------------------------------------------- root plumbing

    private fun env(): String =
        "MA_NAME=${Root.q(_state.value.deviceName)} MA_RECV=${Root.q(RECV_DIR)} MA_PKG=${app.packageName}"

    private suspend fun script(args: String, timeoutMs: Long = 25_000): Root.Out =
        Root.run("${env()} sh $SCRIPT $args", timeoutMs)

    /** Reads the .ko's vermagic out of the bundled asset. */
    private fun assetVermagic(): String? = runCatching {
        val bytes = app.assets.open("metroid-airdrop.ko").use { it.readBytes() }
        val key = "vermagic=".toByteArray()
        var i = 0
        while (i <= bytes.size - key.size) {
            if (bytes[i] == key[0]) {
                var j = 1
                while (j < key.size && bytes[i + j] == key[j]) j++
                if (j == key.size) {
                    var e = i + key.size
                    while (e < bytes.size && bytes[e].toInt() != 0) e++
                    return String(bytes, i + key.size, e - i - key.size)
                }
            }
            i++
        }
        null
    }.getOrNull()

    private fun hasPayload(): Boolean =
        runCatching { (app.assets.list("") ?: emptyArray()).toList().containsAll(listOf("metroid-airdrop.ko", "owly")) }.getOrDefault(false)

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { s -> val b = ByteArray(1 shl 16); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Checks root + kernel/module match. Never loads anything. */
    suspend fun checkCompat() {
        val uname = Root.run("uname -r", 15_000)
        if (uname.code == Root.NO_ROOT || (!uname.ok && uname.code != Root.TIMEOUT && uname.text.contains("denied", true))) {
            _state.update { it.copy(rootState = false, compat = Compat(true, false, message = "Root access was denied or is unavailable. Grant root to this app in your root manager (KernelSU/Magisk) and try again.")) }
            return
        }
        if (!uname.ok) {
            _state.update { it.copy(rootState = false, compat = Compat(true, false, message = "Could not run a root command: ${uname.text.trim().take(160)}")) }
            return
        }
        val kernel = uname.text.trim().lines().last().trim()
        if (!hasPayload()) {
            _state.update { it.copy(rootState = true, compat = Compat(true, false, kernel, "", "This APK was built without the kernel module / owly payload. Use the APK from the release workflow.")) }
            return
        }
        val sup = withContext(Dispatchers.IO) { runCatching { app.assets.open("supported.json").use { String(it.readBytes()) } }.getOrNull() }
        val ownVm = withContext(Dispatchers.IO) { assetVermagic() }
        if (sup == null || ownVm == null) {
            val m = "This APK is missing supported.json or the module's vermagic, so the phone cannot be verified. Use the APK from the CI workflow."
            _state.update { it.copy(rootState = true, compat = Compat(true, false, kernel, ownVm.orEmpty(), m)) }
            return
        }
        val wlan = "/vendor_dlkm/lib/modules/qca_cld3_wcn7750.ko"
        val cfg = "/vendor_dlkm/lib/modules/cfg80211.ko"
        val probe = Root.run(
            "sha256sum $wlan $cfg 2>/dev/null; echo \"VM=\$(grep -a -o 'vermagic=[^[:cntrl:]]*' $wlan | head -1)\"", 30_000
        )
        val sums = probe.text.lines().mapNotNull { l -> l.trim().split(Regex("\\s+")).takeIf { it.size == 2 && it[0].length == 64 }?.let { it[1] to it[0] } }.toMap()
        val stockVm = probe.text.lines().firstOrNull { it.startsWith("VM=") }?.removePrefix("VM=")?.removePrefix("vermagic=").orEmpty()
        fun want(name: String) = Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*\"([0-9a-f]+)\"").find(sup)?.groupValues?.get(1)
        val failure: String? = when {
            !sup.contains("\"$kernel\"") ->
                "Kernel check failed: the phone runs $kernel, which this build was not verified against."
            sums[wlan] == null || sums[wlan] != want("qca_cld3_wcn7750.ko") ->
                "Stock wlan module check failed: /vendor_dlkm qca_cld3_wcn7750.ko differs from the one this build was verified against."
            sums[cfg] == null || sums[cfg] != want("cfg80211.ko") ->
                "cfg80211 check failed: /vendor_dlkm cfg80211.ko differs from the one this build was verified against."
            stockVm.isEmpty() || stockVm != ownVm ->
                "Vermagic check failed: the AWDL module ($ownVm) does not match the stock wlan module ($stockVm)."
            else -> null
        }
        val msg = failure?.let { "$it Rebuild the module for this firmware (see README). AirDrop mode is disabled to avoid a crash." }.orEmpty()
        _state.update { it.copy(rootState = true, compat = Compat(true, failure == null, kernel, ownVm, msg)) }
        log("kernel $kernel -> ${failure ?: "compatible (stock wlan + cfg80211 hashes and vermagic match)"}")
    }

    private suspend fun installPayload(): Boolean {
        val stamp = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime }.getOrDefault(0L)
        val have = Root.run("[ -f $BASE/metroid-airdrop.ko ] && [ -x $BASE/owly ] && [ -f $SCRIPT ] && [ -f $BASE/supported.json ] && echo yes", 10_000).text.contains("yes")
        if (have && prefs.getLong("payload_stamp", -1) == stamp) return true
        _state.update { it.copy(busy = "Installing payload…") }
        log("installing payload")
        val stage = File(app.cacheDir, "stage").apply { deleteRecursively(); mkdirs() }
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                app.assets.open("metroid-airdrop.ko").use { i -> File(stage, "metroid-airdrop.ko").outputStream().use { i.copyTo(it) } }
                app.assets.open("owly").use { i -> File(stage, "owly").outputStream().use { i.copyTo(it) } }
                app.assets.open("supported.json").use { i -> File(stage, "supported.json").outputStream().use { i.copyTo(it) } }
                app.assets.open("scripts/mode.sh").use { i -> File(stage, "mode.sh").outputStream().use { i.copyTo(it) } }
                stage.setReadable(true, false); stage.setExecutable(true, false)
                stage.listFiles()?.forEach { it.setReadable(true, false) }
                true
            }.getOrDefault(false)
        }
        if (!ok) { _state.update { it.copy(error = "Could not unpack the payload from the APK.") }; return false }
        val hashes = stage.listFiles()!!.associate { it.name to sha256(it) }
        val cmd = buildString {
            append("mkdir -p $BASE/run $BASE/home $BASE/state && ")
            for ((n, h) in hashes) append("{ [ \"\$(sha256sum $BASE/$n 2>/dev/null | cut -d' ' -f1)\" = $h ] || cp -f ${Root.q(File(stage, n).path)} $BASE/$n; } && ")
            append("chmod 755 $BASE/owly $BASE/mode.sh && chmod 644 $BASE/metroid-airdrop.ko $BASE/supported.json && ")
            append("for n in ${hashes.keys.joinToString(" ")}; do [ \"\$(sha256sum $BASE/\$n | cut -d' ' -f1)\" = \"\$(sha256sum ${Root.q(stage.path)}/\$n | cut -d' ' -f1)\" ] || exit 9; done")
        }
        val r = Root.run(cmd, 60_000)
        stage.deleteRecursively()
        if (!r.ok) { _state.update { it.copy(error = "Payload install failed (${r.code}): ${r.text.trim().take(200)}") }; return false }
        prefs.edit().putLong("payload_stamp", stamp).apply()
        return true
    }

    // ---------------------------------------------------------------- mode on/off

    fun toggle() { if (_state.value.modeOn) turnOff() else turnOn() }

    fun turnOn() {
        scope.launch {
            opLock.withLock {
                if (_state.value.modeOn || _state.value.busy != null) return@withLock
                _state.update { it.copy(busy = "Turning AirDrop on…", error = null) }
                try {
                    checkCompat()
                    if (!_state.value.compat.ok) { _state.update { it.copy(error = _state.value.compat.message) }; return@withLock }
                    if (!installPayload()) return@withLock
                    _state.update { it.copy(busy = "Turning Wi-Fi off, loading AWDL driver…") }
                    val r = script("on", 90_000)
                    log("mode on rc=${r.code} ${r.text.trim().lines().lastOrNull().orEmpty()}")
                    if (!r.ok) {
                        // `on` already tries to restore; make sure.
                        script("off", 90_000)
                        _state.update { it.copy(error = explainOnFailure(r)) }
                        return@withLock
                    }
                    ModeService.start(app)
                    _state.update { it.copy(modeOn = true) }
                    applyReceiver()
                    startPolling()
                } finally {
                    _state.update { it.copy(busy = null) }
                }
            }
            poll()
        }
    }

    private fun explainOnFailure(r: Root.Out): String {
        val t = r.text
        return when {
            r.code == Root.TIMEOUT -> "Timed out while switching AirDrop on. The original driver and Wi-Fi were restored."
            r.code == 5 || t.contains("ERR compat") -> "Compatibility check failed: ${t.lines().firstOrNull { it.contains("ERR compat") }.orEmpty().removePrefix("ERR compat FAIL ")}. Rebuild the module for this firmware (see README). Nothing was changed on the phone."
            r.code == 3 -> "Loading the AWDL kernel module failed (insmod). The original driver and Wi-Fi were restored. See the log below."
            else -> "AirDrop mode failed (code ${r.code}): ${t.trim().lines().lastOrNull().orEmpty()}. The original driver and Wi-Fi were restored."
        }
    }

    fun turnOff() {
        scope.launch {
            sendJob?.cancel(); sendProc?.destroyForcibly()
            BleWake.stop()
            opLock.withLock {
                _state.update { it.copy(busy = "Restoring driver and Wi-Fi…") }
                try {
                    val r = script("off", 120_000)
                    log("mode off rc=${r.code}")
                    if (!r.ok) {
                        val r2 = script("off", 120_000)
                        log("mode off retry rc=${r2.code}")
                        if (!r2.ok) _state.update { it.copy(error = "Could not fully restore the stock driver (code ${r2.code}). Reboot the phone to restore Wi-Fi.") }
                    }
                } finally {
                    pollJob?.cancel(); pollJob = null
                    ModeService.stop(app)
                    _state.update { it.copy(busy = null, modeOn = false, awdlPeers = emptyList(), incoming = null, rxProgress = null, nearby = emptyList(), scannedOnce = false, send = SendUi()) }
                    Notifier.cancelIncoming(app)
                }
            }
            syncFromDevice()
        }
    }

    /** Called on app start: adopt whatever state the phone is really in. */
    suspend fun syncFromDevice() {
        val p = pollRaw() ?: return
        val on = p.kv["awdl_enable"] == "1" && p.kv["owly"] == "1"
        _state.update { it.copy(rootState = true, modeOn = on) }
        if (on) { ModeService.start(app); startPolling() }
        applyPoll(p)
    }

    /** Last-resort restore, used from the crash handler (blocking). */
    fun emergencyRestoreBlocking() {
        if (!this::app.isInitialized || !_state.value.modeOn) return
        runCatching { Root.runBlocking("sh $SCRIPT off", 60_000) }
    }

    // ---------------------------------------------------------------- polling

    private class Poll(val kv: Map<String, String>, val peers: String, val staging: List<Long>, val receive: String)

    private suspend fun pollRaw(): Poll? {
        val r = Root.run("sh $SCRIPT poll 2>/dev/null", 15_000)
        if (r.code == Root.NO_ROOT) { _state.update { it.copy(rootState = false) }; return null }
        if (!r.ok) return null
        val kv = linkedMapOf<String, String>()
        var section = ""
        val peers = StringBuilder(); val staging = mutableListOf<Long>(); val rx = StringBuilder()
        for (l in r.text.lines()) {
            when {
                l == "--peers" -> section = "peers"
                l == "--staging" -> section = "staging"
                l == "--receive" -> section = "receive"
                l == "--end" -> section = ""
                section == "peers" -> peers.appendLine(l)
                section == "staging" -> l.trim().toLongOrNull()?.let { staging += it }
                section == "receive" -> rx.appendLine(l)
                l.contains('=') -> kv[l.substringBefore('=')] = l.substringAfter('=')
            }
        }
        return Poll(kv, peers.toString(), staging, rx.toString())
    }

    private fun applyPoll(p: Poll) {
        val awdl = Parsers.awdlPeers(p.peers)
        val inc = Parsers.incoming(p.receive)
        val pending = inc?.takeIf { it.key != answeredKey }
        val staged = p.staging.sum()
        val progress = if (inc != null && !inc.needsAnswer && inc.totalBytes > 0) (staged.toFloat() / inc.totalBytes).coerceIn(0f, 1f) else null
        val left = if (autoUntil > 0) ((autoUntil - System.currentTimeMillis()) / 1000).toInt().coerceAtLeast(0) else 0
        _state.update {
            it.copy(
                driver = p.kv["driver"] ?: "unknown", mon = p.kv["mon"] ?: "absent", tap = p.kv["tap"] ?: "absent",
                owly = p.kv["owly"] == "1", awdlPeers = awdl,
                incoming = pending, rxProgress = progress, autoLeftS = left, bleStatus = BleWake.lastResult,
            )
        }
        if (pending != null && pending.needsAnswer && notifiedKey != pending.key) {
            notifiedKey = pending.key
            Notifier.incoming(app, pending)
        }
        if (inc == null) { Notifier.cancelIncoming(app); answeredKey = null }
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            while (isActive) {
                poll()
                delay(if (_state.value.incoming != null) 700 else 2000)
            }
        }
    }

    private suspend fun poll() {
        val p = pollRaw() ?: return
        // mode vanished underneath us (watchdog / manual rmmod)
        if (_state.value.modeOn && _state.value.busy == null && p.kv["awdl_enable"] != "1") {
            log("AWDL went away; resetting")
            _state.update { it.copy(modeOn = false, error = "AirDrop mode stopped unexpectedly. The original driver was restored.") }
            ModeService.stop(app); pollJob?.cancel(); pollJob = null
            return
        }
        applyPoll(p)
        // auto-accept window elapsed -> fall back to Ask
        if (autoUntil in 1..System.currentTimeMillis() && _state.value.rxMode == ReceiveMode.AUTO) {
            log("auto-accept window over; switching to Ask")
            setReceiveMode(ReceiveMode.ASK)
        }
        val files = listReceived()
        if (files.size != lastReceivedCount) {
            if (lastReceivedCount >= 0 && files.size > lastReceivedCount) Notifier.received(app, files.first().name)
            lastReceivedCount = files.size
        }
        _state.update { it.copy(received = files) }
    }

    private suspend fun listReceived(): List<ReceivedFile> {
        val r = Root.run("sh $SCRIPT list", 10_000)
        if (!r.ok) return _state.value.received
        return r.text.lines().mapNotNull { l ->
            val p = l.split('|', limit = 3)
            if (p.size < 3) null else ReceivedFile(File(p[2]).name, p[0].toLongOrNull() ?: 0, (p[1].toLongOrNull() ?: 0) * 1000)
        }.sortedByDescending { it.timeMs }
    }

    fun refreshReceived() { scope.launch { _state.update { it.copy(received = listReceived()) } } }

    fun answer(accept: Boolean) {
        val inc = _state.value.incoming ?: return
        answeredKey = inc.key
        _state.update { it.copy(incoming = if (accept) inc.copy(needsAnswer = false) else null) }
        Notifier.cancelIncoming(app)
        scope.launch { val r = script(if (accept) "rx-answer y" else "rx-answer n", 10_000); log("answer ${if (accept) "accept" else "decline"} rc=${r.code}") }
    }

    // ---------------------------------------------------------------- nearby / send

    fun scan() {
        if (!_state.value.modeOn || _state.value.scanning) return
        scope.launch {
            _state.update { it.copy(scanning = true, error = null) }
            BleWake.start(app)
            _state.update { it.copy(bleStatus = BleWake.lastResult) }
            try {
                val name = _state.value.deviceName
                val r = script("owly browse --iface awdl0 --name ${Root.q(name)} --no-ble --seconds 10", 40_000)
                log("browse rc=${r.code}: ${r.text.lines().filter { it.isNotBlank() }.takeLast(4).joinToString(" | ")}")
                val found = Parsers.merge(Parsers.browse(r.text.lines()), _state.value.awdlPeers)
                // AWDL-only peers are shown too (no AirDrop name yet), after the named ones
                val extras = _state.value.awdlPeers.filter { p -> found.none { it.mac == p.mac } }.map { it.copy(name = "", viaAirDrop = false) }
                _state.update { it.copy(nearby = found + extras, scannedOnce = true, bleStatus = BleWake.lastResult) }
            } finally {
                BleWake.stop()
                _state.update { it.copy(scanning = false) }
            }
        }
    }

    private fun displayName(uri: Uri): String =
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

    fun send(peer: Peer?, uris: List<Uri>) {
        if (!_state.value.modeOn || uris.isEmpty()) return
        sendJob?.cancel()
        sendJob = scope.launch {
            _state.update { it.copy(send = SendUi(SendUi.Phase.PREPARING, "Preparing files…"), error = null) }
            val out = File(app.cacheDir, "outbox").apply { deleteRecursively(); mkdirs() }
            val files = withContext(Dispatchers.IO) {
                uris.mapIndexedNotNull { i, u ->
                    runCatching {
                        val n = displayName(u).replace('/', '_')
                        val f = File(out, if (File(out, n).exists()) "$i-$n" else n)
                        app.contentResolver.openInputStream(u)!!.use { s -> f.outputStream().use { s.copyTo(it) } }
                        f.setReadable(true, false); f
                    }.getOrNull()
                }
            }
            if (files.isEmpty()) { _state.update { it.copy(send = SendUi(SendUi.Phase.FAILED, "Could not read the selected files.")) }; return@launch }
            out.setReadable(true, false); out.setExecutable(true, false)
            val total = files.sumOf { it.length() }
            BleWake.start(app)
            _state.update { it.copy(bleStatus = BleWake.lastResult) }
            val started = System.currentTimeMillis()
            _state.update { it.copy(send = SendUi(SendUi.Phase.SENDING, "Looking for ${peer?.title ?: "a receiver"}…")) }
            val target = when {
                peer?.mac != null -> "--mac ${peer.mac}"
                !peer?.name.isNullOrBlank() -> "--to ${Root.q(peer!!.name)}"
                else -> ""
            }
            val cmd = "${env()} sh $SCRIPT owly send --iface awdl0 --name ${Root.q(_state.value.deviceName)} --no-ble --seconds 60 $target " +
                files.joinToString(" ") { Root.q(it.path) }
            val timeout = 120_000L + total / 100_000L * 2_000L // ~50 KB/s worst case
            val tick = launch { while (isActive) { delay(1000); _state.update { s -> if (s.send.phase == SendUi.Phase.SENDING) s.copy(send = s.send.copy(elapsedS = ((System.currentTimeMillis() - started) / 1000).toInt())) else s } } }
            val lines = mutableListOf<String>()
            val pct = Regex("""(\d{1,3})\s*%""")
            val r = withContext(Dispatchers.IO) {
                Root.runBlocking(cmd, timeout) { l ->
                    lines += l
                    val m = pct.findAll(l).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
                    _state.update { s -> s.copy(send = s.send.copy(message = l.trim().take(120).ifBlank { s.send.message }, progress = m?.let { it / 100f } ?: s.send.progress)) }
                }
            }
            tick.cancel()
            BleWake.stop()
            log("send rc=${r.code}: ${lines.filter { it.isNotBlank() }.takeLast(3).joinToString(" | ")}")
            val last = lines.lastOrNull { it.isNotBlank() }?.trim().orEmpty()
            _state.update {
                it.copy(
                    bleStatus = BleWake.lastResult,
                    send = if (r.ok) SendUi(SendUi.Phase.DONE, "Sent ${files.size} file(s) · ${total / 1024} KB", 1f, ((System.currentTimeMillis() - started) / 1000).toInt())
                    else SendUi(SendUi.Phase.FAILED, if (r.code == Root.TIMEOUT) "Timed out." else last.ifBlank { "Send failed (code ${r.code})." }),
                )
            }
            out.deleteRecursively()
        }
    }

    fun cancelSend() {
        sendJob?.cancel()
        scope.launch { Root.run("pkill -f '$BASE/owly send' ; pkill -f 'owly send'; true", 5_000) }
        BleWake.stop()
        _state.update { it.copy(send = SendUi()) }
    }

    fun clearSend() { _state.update { it.copy(send = SendUi()) } }
    fun dismissError() { _state.update { it.copy(error = null) } }
    fun recheck() { scope.launch { checkCompat() } }
}
