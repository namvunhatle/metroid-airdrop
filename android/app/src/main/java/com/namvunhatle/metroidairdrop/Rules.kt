package com.namvunhatle.metroidairdrop

/**
 * Pure decisions shared by Engine and the unit tests.
 *
 * Nothing in this file may touch Android APIs: it is compiled into the JVM unit-test source set
 * as-is, so it has to stay plain Kotlin.
 */

/** What the AWDL kernel module was ABI-verified against (kernel/abi/supported.json). */
data class Supported(
    val kernels: List<String>,
    val fingerprints: List<String>,
    val stockModules: Map<String, String>,
)

/** A compat verdict. [message] is what the UI shows; it is empty when the check passed. */
data class CompatVerdict(val ok: Boolean, val reason: String = "") {
    val message: String
        get() = if (ok) "" else "$reason Rebuild the module for this firmware (see README). AirDrop mode is disabled to avoid a crash."
}

object CompatRules {
    const val WLAN_MODULE = "qca_cld3_wcn7750.ko"
    const val CFG_MODULE = "cfg80211.ko"

    private val kernelsBlock = Regex("\"kernels\"\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
    private val fingerprintsBlock = Regex("\"fingerprints\"\\s*:\\s*\\[(.*?)]", RegexOption.DOT_MATCHES_ALL)
    private val modulesBlock = Regex("\"stock_modules\"\\s*:\\s*\\{(.*?)}", RegexOption.DOT_MATCHES_ALL)
    private val quoted = Regex("\"([^\"]*)\"")
    private val entry = Regex("\"([^\"]+)\"\\s*:\\s*\"([^\"]*)\"")

    /**
     * Minimal reader for supported.json. The file is maintained by hand and only has three
     * top-level fields, so a full JSON parser is not worth a dependency. Returns null when the
     * kernel list is absent or empty: a build without it cannot gate the module.
     */
    fun parseSupported(json: String): Supported? {
        val kernels = kernelsBlock.find(json)
            ?.groupValues?.get(1)
            ?.let { body -> quoted.findAll(body).map { it.groupValues[1] }.toList() }
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        val fingerprints = fingerprintsBlock.find(json)
            ?.groupValues?.get(1)
            ?.let { body -> quoted.findAll(body).map { it.groupValues[1] }.toList() }
            .orEmpty()
        val modules = modulesBlock.find(json)
            ?.groupValues?.get(1)
            ?.let { body -> entry.findAll(body).associate { it.groupValues[1] to it.groupValues[2] } }
            .orEmpty()
        return Supported(kernels, fingerprints, modules)
    }

    /**
     * Parses `sha256sum` output into a map keyed by file name.
     *
     * `sha256sum` prints back the path it was given, but the rules look modules up by file name
     * ([WLAN_MODULE]/[CFG_MODULE]), so the key has to be the basename. Lines that are not a
     * checksum — the `VM=...` probe, sha256sum's own errors ("No such file or directory"), short
     * or malformed columns — are skipped. Accepts the `*` binary-mode marker sha256sum may print.
     */
    fun parseShaSums(output: String): Map<String, String> =
        output.lines().mapNotNull { line ->
            val cols = line.trim().split(Regex("\\s+"))
            if (cols.size < 2) return@mapNotNull null
            val digest = cols[0]
            if (digest.length != 64 || !digest.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return@mapNotNull null
            val name = cols[1].removePrefix("*").substringAfterLast('/')
            if (name.isEmpty()) null else name to digest.lowercase()
        }.toMap()

    /**
     * Mirrors the gate in mode.sh: kernel build, stock module hashes, and vermagic all have to
     * match what this APK was verified against.
     */
    fun evaluate(
        kernel: String,
        supported: Supported,
        stockSums: Map<String, String>,
        stockVermagic: String,
        moduleVermagic: String,
    ): CompatVerdict {
        val reason: String? = when {
            kernel !in supported.kernels ->
                "Kernel check failed: the phone runs $kernel, which this build was not verified against."
            stockSums[WLAN_MODULE] == null || stockSums[WLAN_MODULE] != supported.stockModules[WLAN_MODULE] ->
                "Stock wlan module check failed: /vendor_dlkm $WLAN_MODULE differs from the one this build was verified against."
            stockSums[CFG_MODULE] == null || stockSums[CFG_MODULE] != supported.stockModules[CFG_MODULE] ->
                "cfg80211 check failed: /vendor_dlkm $CFG_MODULE differs from the one this build was verified against."
            stockVermagic.isEmpty() || stockVermagic != moduleVermagic ->
                "Vermagic check failed: the AWDL module ($moduleVermagic) does not match the stock wlan module ($stockVermagic)."
            else -> null
        }
        return CompatVerdict(reason == null, reason.orEmpty())
    }
}

/** What the `poll` section of mode.sh says the phone is currently doing. */
enum class PollState { OFF, ON, HALF_ON }

object PollRules {
    /**
     * ON: AWDL module loaded and owly running.
     * HALF_ON: AWDL is loaded but owly is not — the stock driver/Wi-Fi must be restored.
     * OFF: AWDL is not loaded.
     */
    fun stateOf(awdlEnable: String?, owly: String?): PollState = when {
        awdlEnable == "1" && owly == "1" -> PollState.ON
        awdlEnable == "1" -> PollState.HALF_ON
        else -> PollState.OFF
    }

    fun needsRestore(state: PollState): Boolean = state == PollState.HALF_ON
}

/** Result of the first-run checklist. Permissions never block Continue; they only warn. */
data class OnboardGate(
    val canContinue: Boolean,
    val blockedBy: String?,          // "root" | "compat" | null
    val bluetoothMissing: Boolean,
    val notificationsMissing: Boolean,
)

object OnboardingRules {
    /**
     * Continue is enabled only with root and a passing compat check. Bluetooth is optional (the
     * app can still receive), so it is reported as a warning instead of a blocker.
     */
    fun gate(
        rootState: Boolean?,
        compatOk: Boolean,
        bluetoothGranted: Boolean,
        notificationsGranted: Boolean,
    ): OnboardGate {
        val blockedBy = when {
            rootState != true -> "root"
            !compatOk -> "compat"
            else -> null
        }
        return OnboardGate(
            canContinue = blockedBy == null,
            blockedBy = blockedBy,
            bluetoothMissing = !bluetoothGranted,
            notificationsMissing = !notificationsGranted,
        )
    }
}
