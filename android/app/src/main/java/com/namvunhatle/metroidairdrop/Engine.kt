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

data class Compat(val checked: Boolean = false, val ok: Boolean = false, val kernel: String = "", val module: String = "", val message: String = "")
data class ReceivedFile(val name: String, val size: Long, val timeMs: Long)
data class SendUi(
    val phase: Phase = Phase.IDLE,
    val peerKey: String? = null,
    val peerName: String = "",
    val message: String = "",
    val progress: Float? = null,
    val elapsedS: Int = 0,
    val fileLabel: String = "",
    val totalBytes: Long = 0,
) {
    enum class Phase { IDLE, PREPARING, SENDING, DONE, FAILED }
}

data class UiState(
    val polled: Boolean = false,              // false until the first look at the phone finished (UI shows a skeleton)
    val rootState: Boolean? = null,           // null = not asked yet
    val compat: Compat = Compat(),
    val modeOn: Boolean = false,
    val busy: String? = null,                 // "Turning AirDrop on…"
    val startedByShare: Boolean = false,      // the share sheet switched the mode on (so it may offer to switch it off)
    val driver: String = "unknown",           // awdl | stock | none | unknown
    val mon: String = "absent",
    val tap: String = "absent",
    val owly: Boolean = false,
    val awdlPeerCount: Int = 0,
    val channelLabel: String = "",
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
    val wifiAck: Boolean = false,
    val idleMin: Int = 10,                    // 0 = never
    val idleLeftS: Int = 0,
    val autoTrust: Boolean = false,
    val trusted: Set<String> = emptySet(),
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
    @Volatile private var restoringHalf = false
    @Volatile private var sendProc: Process? = null
    private var answeredKey: String? = null
    private var notifiedKey: String? = null
    private var lastReceivedCount = -1
    @Volatile private var lastActivity = System.currentTimeMillis()
    private val seen = linkedMapOf<String, Peer>()
    private const val PEER_TTL_MS = 60_000L

    private val prefs get() = app.getSharedPreferences("metroid", Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (this::app.isInitialized) return
        app = ctx.applicationContext
        val name = prefs.getString("name", null) ?: "Nothing Phone (3)"
        _state.update {
            it.copy(
                deviceName = name,
                wifiAck = prefs.getBoolean("wifi_ack", false),
                idleMin = prefs.getInt("idle_min", 10),
                autoTrust = prefs.getBoolean("auto_trust", false),
                trusted = prefs.getStringSet("trusted", emptySet())!!.toSet(),
            )
        }
        Notifier.ensureChannels(app)
        scope.launch { syncFromDevice() }
    }

    private fun log(msg: String) {
        Log.i(TAG, msg)
        val line = "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())} $msg"
        _state.update { it.copy(log = (it.log + line).takeLast(80)) }
    }

    private fun touch() { lastActivity = System.currentTimeMillis() }

    // ---------------------------------------------------------------- settings

    fun setDeviceName(n: String) {
        val v = n.trim().take(40).ifBlank { "Nothing Phone (3)" }
        prefs.edit().putString("name", v).apply()
        _state.update { it.copy(deviceName = v) }
        // takes effect the next time AirDrop mode is switched on
    }

    fun ackWifi() { prefs.edit().putBoolean("wifi_ack", true).apply(); _state.update { it.copy(wifiAck = true) } }

    fun setIdleMinutes(m: Int) {
        prefs.edit().putInt("idle_min", m).apply(); touch()
        _state.update { it.copy(idleMin = m) }
        if (_state.value.modeOn) Notifier.updateMode(app, _state.value)
    }

    fun setAutoTrust(on: Boolean) { prefs.edit().putBoolean("auto_trust", on).apply(); _state.update { it.copy(autoTrust = on) } }

    fun forgetTrusted() { prefs.edit().remove("trusted").apply(); _state.update { it.copy(trusted = emptySet()) } }

    private fun trust(name: String) {
        val set = _state.value.trusted + Peer.keyFor(name, null)
        prefs.edit().putStringSet("trusted", set).apply()
        _state.update { it.copy(trusted = set) }
    }

    /** The receiver always runs while the mode is on. Each request is answered from a notification (or auto-accepted for known senders). */
    private suspend fun applyReceiver() {
        answeredKey = null
        script("rx-start ask")
        log("receiver started")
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

    private val managers = mapOf(
        "me.weishu.kernelsu" to "KernelSU Manager", "com.rifsxd.ksunext" to "KernelSU Next", "com.sukisu.ultra" to "SukiSU Ultra",
        "me.bmax.apatch" to "APatch", "com.topjohnwu.magisk" to "Magisk",
    )

    private fun rootMessage(): String {
        val pm = app.packageManager
        val have = managers.entries.firstOrNull { e -> runCatching { pm.getPackageInfo(e.key, 0) }.isSuccess }?.value
        return if (have != null) "Root was denied. Open $have, find Metroid AirDrop under Superuser and allow it, then come back."
        else "Root was denied and no root manager app is installed. KernelSU only gives root to apps on its allowlist " +
            "(/data/adb/ksu/.allowlist), which is normally edited by the KernelSU Manager app; `ksud` on this phone cannot add an app. " +
            "Install a manager (KernelSU Manager, KernelSU Next, SukiSU or APatch) and allow Metroid AirDrop under Superuser."
    }

    /** Checks root + kernel/module match. Never loads anything. */
    suspend fun checkCompat() {
        val uname = Root.run("uname -r", 15_000)
        if (uname.code == Root.NO_ROOT || (!uname.ok && uname.code != Root.TIMEOUT && uname.text.contains("denied", true))) {
            _state.update { it.copy(rootState = false, compat = Compat(true, false, message = rootMessage())) }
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

    /** [fromShare]: the share sheet asked for it, so it may offer to switch the mode off again when it is done. */
    fun turnOn(fromShare: Boolean = false) {
        scope.launch {
            opLock.withLock {
                if (_state.value.modeOn || _state.value.busy != null) return@withLock
                restoringHalf = false
                touch()
                _state.update { it.copy(busy = "Turning AirDrop on…", error = null, startedByShare = fromShare) }
                var ok = false
                try {
                    checkCompat()
                    if (!_state.value.compat.ok) { _state.update { it.copy(error = _state.value.compat.message) }; return@withLock }
                    if (!installPayload()) return@withLock
                    _state.update { it.copy(busy = "Switching Wi-Fi off and loading the AWDL driver…") }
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
                    ok = true
                } finally {
                    _state.update { it.copy(busy = null) }
                }
                if (!ok) _state.update { it.copy(startedByShare = false) }
            }
            poll()
            if (_state.value.modeOn) scan()
        }
    }

    private fun explainOnFailure(r: Root.Out): String {
        val t = r.text
        return when {
            r.code == Root.TIMEOUT -> "Timed out while switching AirDrop on. The original driver and Wi-Fi were restored."
            r.code == 5 || t.contains("ERR compat") -> "Compatibility check failed: ${t.lines().firstOrNull { it.contains("ERR compat") }.orEmpty().removePrefix("ERR compat FAIL ")}. Rebuild the module for this firmware (see README). Nothing was changed on the phone."
            r.code == 3 -> "Loading the AWDL kernel module failed (insmod). The original driver and Wi-Fi were restored. See Diagnostics."
            else -> "AirDrop mode failed (code ${r.code}): ${t.trim().lines().lastOrNull().orEmpty()}. The original driver and Wi-Fi were restored."
        }
    }

    fun turnOff(reason: String? = null) {
        scope.launch {
            sendJob?.cancel(); sendProc?.destroyForcibly()
            BleWake.stop()
            opLock.withLock {
                _state.update { it.copy(busy = "Restoring the original driver and Wi-Fi…") }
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
                    restoringHalf = false
                    ModeService.stop(app)
                    seen.clear()
                    _state.update { it.copy(busy = null, modeOn = false, startedByShare = false, awdlPeerCount = 0, incoming = null, rxProgress = null, nearby = emptyList(), scannedOnce = false, send = SendUi(), idleLeftS = 0) }
                    Notifier.cancelIncoming(app)
                    if (reason != null) Notifier.info(app, "AirDrop turned off", reason)
                }
            }
            syncFromDevice()
        }
    }

    /** Called on app start: adopt whatever state the phone is really in. */
    suspend fun syncFromDevice() {
        val p = pollRaw()
        if (p == null) { _state.update { it.copy(polled = true) }; return }
        val awdl = p.kv["awdl_enable"] == "1"
        val owly = p.kv["owly"] == "1"
        if (awdl && !owly) {
            // A previous run died mid-mode: the driver is still loaded but owly is gone. Restore
            // the stock driver and Wi-Fi before showing anything; never report Off while AWDL is up.
            _state.update { it.copy(rootState = true, polled = true) }
            // Do not fight a turn-on that is still bringing owly up.
            if (_state.value.busy == null) restoreHalfOn() else applyPoll(p)
            return
        }
        val on = awdl && owly
        _state.update { it.copy(rootState = true, modeOn = on, polled = true) }
        if (on) {
            touch(); ModeService.start(app); startPolling()
            ensureWatchdog()
        }
        applyPoll(p)
    }

    /** The driver is loaded but the mode is not healthy. Put the stock driver and Wi-Fi back. */
    private suspend fun restoreHalfOn() {
        if (restoringHalf) return
        restoringHalf = true
        try {
            log("AWDL is loaded but owly is not running; restoring the stock driver")
            _state.update { it.copy(rootState = true, polled = true, busy = "Restoring the original driver and Wi-Fi…") }
            val r = script("off", 120_000)
            log("half-on restore rc=${r.code}")
            _state.update {
                it.copy(
                    busy = null, modeOn = false,
                    error = if (r.ok) null else "AirDrop mode was left half on and the stock driver could not be restored (code ${r.code}). Reboot the phone to restore Wi-Fi.",
                )
            }
            pollRaw()?.let { applyPoll(it) }
        } finally {
            restoringHalf = false
        }
    }

    /** Make sure the root watchdog exists whenever the mode is on (it may have been killed). */
    private suspend fun ensureWatchdog() {
        val r = script("watchdog-ensure", 20_000)
        if (!r.ok) log("watchdog-ensure rc=${r.code} ${r.text.trim().take(120)}")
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

    private var lastAwdl: List<Peer> = emptyList()

    private fun applyPoll(p: Poll) {
        lastAwdl = Parsers.awdlPeers(p.peers)
        val inc = Parsers.incoming(p.receive)
        val pending = inc?.takeIf { it.key != answeredKey }
        val staged = p.staging.sum()
        val progress = if (inc != null && !inc.needsAnswer && inc.totalBytes > 0) (staged.toFloat() / inc.totalBytes).coerceIn(0f, 1f) else null
        if (inc != null || staged > 0) touch()
        _state.update {
            it.copy(
                driver = p.kv["driver"] ?: "unknown", mon = p.kv["mon"] ?: "absent", tap = p.kv["tap"] ?: "absent",
                owly = p.kv["owly"] == "1", awdlPeerCount = lastAwdl.size,
                channelLabel = when (p.kv["channel"]) { "149" -> "149 (5 GHz)"; "44" -> "44 (5 GHz)"; "6" -> if (p.kv["channel_fallback"] == "1") "6 (fallback)" else "6 (2.4 GHz)"; else -> "" },
                incoming = pending, rxProgress = progress, bleStatus = BleWake.lastResult,
            )
        }
        if (pending != null && pending.needsAnswer && notifiedKey != pending.key) {
            notifiedKey = pending.key
            val s = _state.value
            if (s.autoTrust && Peer.keyFor(pending.sender, null) in s.trusted) {
                log("auto-accepting ${pending.sender} (known device)")
                answer(true)
                Notifier.info(app, "Receiving from ${pending.sender}", "Accepted automatically")
            } else {
                Notifier.incoming(app, pending)
            }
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
        val s = _state.value
        if (s.modeOn && s.busy == null) {
            // mode vanished underneath us (watchdog / manual rmmod)
            if (p.kv["awdl_enable"] != "1") {
                log("AWDL went away; resetting")
                _state.update { it.copy(modeOn = false, error = "AirDrop mode stopped unexpectedly. The original driver was restored.") }
                ModeService.stop(app); pollJob?.cancel(); pollJob = null
                return
            }
            // driver still up but owly died: restore instead of pretending the mode is off
            if (p.kv["owly"] != "1") {
                if (!restoringHalf) {
                    restoringHalf = true
                    log("owly stopped while AWDL is on; restoring the stock driver")
                    turnOff("AirDrop stopped unexpectedly. The original driver and Wi-Fi are back.")
                }
                return
            }
        }
        applyPoll(p)
        val files = listReceived()
        if (files.size != lastReceivedCount) {
            if (lastReceivedCount >= 0 && files.size > lastReceivedCount) {
                touch()
                Notifier.received(app, files.take(files.size - lastReceivedCount).map { it.name })
            }
            lastReceivedCount = files.size
        }
        _state.update { it.copy(received = files, polled = true) }
        idleCheck()
    }

    private fun idleCheck() {
        val s = _state.value
        if (!s.modeOn || s.busy != null) return
        val active = s.send.phase == SendUi.Phase.SENDING || s.send.phase == SendUi.Phase.PREPARING || s.scanning || s.incoming != null || s.rxProgress != null
        if (active) touch()
        if (s.idleMin <= 0) { if (s.idleLeftS != 0) _state.update { it.copy(idleLeftS = 0) }; return }
        val left = (s.idleMin * 60_000L - (System.currentTimeMillis() - lastActivity)) / 1000
        _state.update { it.copy(idleLeftS = left.toInt().coerceAtLeast(0)) }
        if (left <= 0) {
            log("idle for ${s.idleMin} min; turning AirDrop off")
            turnOff("It was idle for ${s.idleMin} min. The original driver and Wi-Fi are back.")
        }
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
        touch()
        if (accept) trust(inc.sender)
        _state.update { it.copy(incoming = if (accept) inc.copy(needsAnswer = false) else null) }
        Notifier.cancelIncoming(app)
        scope.launch { val r = script(if (accept) "rx-answer y" else "rx-answer n", 10_000); log("answer ${if (accept) "accept" else "decline"} rc=${r.code}") }
    }

    // ---------------------------------------------------------------- opening received files

    /** Copies a received file (readable only by root) into the app cache and returns a content uri for it. */
    suspend fun stageReceived(name: String): Uri? {
        val dir = File(app.cacheDir, "open").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        dir.setReadable(true, false); dir.setExecutable(true, false)
        val dst = File(dir, name)
        val r = Root.run("cp -f ${Root.q("$RECV_DIR/$name")} ${Root.q(dst.path)} && chmod 666 ${Root.q(dst.path)}", 30_000)
        if (!r.ok || !dst.exists()) { log("stage $name failed: ${r.text.trim().take(120)}"); return null }
        return androidx.core.content.FileProvider.getUriForFile(app, "${app.packageName}.files", dst)
    }

    // ---------------------------------------------------------------- nearby / send

    /** Scans only if the last scan is older than [maxAgeMs]. */
    fun scanIfStale(maxAgeMs: Long = 45_000) {
        val s = _state.value
        if (!s.modeOn || s.scanning || s.busy != null || s.send.phase == SendUi.Phase.SENDING) return
        if (!s.scannedOnce || System.currentTimeMillis() - lastScanAt > maxAgeMs) scan()
    }

    @Volatile private var lastScanAt = 0L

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
                val now = System.currentTimeMillis()
                Parsers.merge(Parsers.browse(r.text.lines()), lastAwdl).forEach { seen[it.key] = it.copy(lastSeen = now) }
                seen.entries.removeAll { now - it.value.lastSeen > PEER_TTL_MS }
                lastScanAt = now
                _state.update { it.copy(nearby = seen.values.sortedBy { p -> p.title.lowercase() }, scannedOnce = true, bleStatus = BleWake.lastResult) }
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

    /** Copies the chosen uris into the app's outbox right away (a share sheet's uri grant only lasts while it is open). */
    suspend fun prepareFiles(uris: List<Uri>): List<File> = withContext(Dispatchers.IO) {
        val out = File(app.cacheDir, "outbox").apply { deleteRecursively(); mkdirs() }
        out.setReadable(true, false); out.setExecutable(true, false)
        uris.mapIndexedNotNull { i, u ->
            runCatching {
                val n = displayName(u).replace('/', '_')
                val f = File(out, if (File(out, n).exists()) "$i-$n" else n)
                app.contentResolver.openInputStream(u)!!.use { s -> f.outputStream().use { s.copyTo(it) } }
                f.setReadable(true, false); f
            }.getOrNull()
        }
    }

    private fun fileLabel(files: List<File>) = if (files.size == 1) files[0].name else "${files.size} files"

    fun send(peer: Peer, files: List<File>) {
        if (!_state.value.modeOn || files.isEmpty()) return
        sendJob?.cancel()
        touch()
        val total = files.sumOf { it.length() }
        val label = fileLabel(files)
        sendJob = scope.launch {
            BleWake.start(app)
            _state.update { it.copy(bleStatus = BleWake.lastResult, error = null) }
            val started = System.currentTimeMillis()
            fun ui(phase: SendUi.Phase, msg: String, progress: Float? = null) =
                SendUi(phase, peer.key, peer.title, msg, progress, ((System.currentTimeMillis() - started) / 1000).toInt(), label, total)
            _state.update { it.copy(send = ui(SendUi.Phase.SENDING, "Waiting for ${peer.title}…")) }
            val target = when {
                peer.mac != null -> "--mac ${peer.mac}"
                peer.name.isNotBlank() -> "--to ${Root.q(peer.name)}"
                else -> ""
            }
            val cmd = "${env()} sh $SCRIPT owly send --iface awdl0 --name ${Root.q(_state.value.deviceName)} --no-ble --seconds 60 $target " +
                files.joinToString(" ") { Root.q(it.path) }
            val timeout = 120_000L + total / 100_000L * 2_000L // ~50 KB/s worst case
            val tick = launch {
                while (isActive) {
                    delay(1000); touch()
                    _state.update { s -> if (s.send.phase == SendUi.Phase.SENDING) s.copy(send = s.send.copy(elapsedS = ((System.currentTimeMillis() - started) / 1000).toInt())) else s }
                }
            }
            val lines = mutableListOf<String>()
            val pct = Regex("""(\d{1,3})\s*%""")
            val r = withContext(Dispatchers.IO) {
                Root.runBlocking(cmd, timeout) { l ->
                    lines += l
                    val m = pct.findAll(l).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()
                    if (m != null) _state.update { s -> s.copy(send = s.send.copy(progress = m / 100f)) }
                }
            }
            tick.cancel()
            BleWake.stop()
            touch()
            val joined = lines.filter { it.isNotBlank() }
            log("send rc=${r.code}: ${joined.takeLast(3).joinToString(" | ")}")
            val result = if (r.ok) ui(SendUi.Phase.DONE, "Sent $label · ${fmtBytes(total)}", 1f)
            else ui(SendUi.Phase.FAILED, failureReason(r, joined, peer))
            _state.update { it.copy(bleStatus = BleWake.lastResult, send = result) }
            File(app.cacheDir, "outbox").deleteRecursively()
            if (r.ok) { delay(8_000); _state.update { s -> if (s.send.phase == SendUi.Phase.DONE && s.send.peerKey == peer.key) s.copy(send = SendUi()) else s } }
        }
    }

    private fun failureReason(r: Root.Out, lines: List<String>, peer: Peer): String {
        val all = lines.joinToString(" ").lowercase()
        val last = lines.lastOrNull()?.trim().orEmpty()
        return when {
            r.code == Root.TIMEOUT -> "Timed out. ${peer.title} did not respond."
            "declin" in all || "rejected" in all -> "${peer.title} declined the files."
            "withdrawn" in all -> "The request was cancelled."
            "no receiver" in all || "not found" in all || "couldn't find" in all || "could not find" in all || "no airdrop" in all ->
                "Couldn't reach ${peer.title}. Open AirDrop there and choose Everyone."
            last.isNotBlank() -> last.take(140)
            else -> "Send failed (code ${r.code})."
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

    fun fmtBytes(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> "${"%.0f".format(b / 1024.0)} KB"
        b < 1024L * 1024 * 1024 -> "${"%.1f".format(b / 1048576.0)} MB"
        else -> "${"%.2f".format(b / 1073741824.0)} GB"
    }
}
