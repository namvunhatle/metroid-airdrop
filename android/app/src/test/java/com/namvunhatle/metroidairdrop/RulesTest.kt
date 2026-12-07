package com.namvunhatle.metroidairdrop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompatRulesTest {
    private val json = """
        {
          "_comment": "test fixture",
          "kernels": [
            "6.6.127-android15-test"
          ],
          "fingerprints": [
            "Nothing/Metroid/Metroid:17/TEST:user/release-keys"
          ],
          "stock_modules": {
            "qca_cld3_wcn7750.ko": "114c6207acf7ac045a04fba44da0be0f81ae19fc82bb44721c8d5ef103870c54",
            "cfg80211.ko": "018bf0717287dc04971546935a41afd49112b39abd5abd37b438831008511304"
          }
        }
    """.trimIndent()

    private val supported = Supported(
        kernels = listOf("6.6.127-android15-test"),
        fingerprints = listOf("Nothing/Metroid/Metroid:17/TEST:user/release-keys"),
        stockModules = mapOf(
            CompatRules.WLAN_MODULE to "aaaa",
            CompatRules.CFG_MODULE to "bbbb",
        ),
    )

    @Test
    fun `parseSupported reads kernels fingerprints and stock modules`() {
        val parsed = CompatRules.parseSupported(json)!!
        assertEquals(listOf("6.6.127-android15-test"), parsed.kernels)
        assertEquals(listOf("Nothing/Metroid/Metroid:17/TEST:user/release-keys"), parsed.fingerprints)
        assertEquals(2, parsed.stockModules.size)
        assertEquals(
            "114c6207acf7ac045a04fba44da0be0f81ae19fc82bb44721c8d5ef103870c54",
            parsed.stockModules[CompatRules.WLAN_MODULE],
        )
        assertEquals(
            "018bf0717287dc04971546935a41afd49112b39abd5abd37b438831008511304",
            parsed.stockModules[CompatRules.CFG_MODULE],
        )
    }

    @Test
    fun `parseSupported rejects JSON without a kernel list`() {
        assertNull(CompatRules.parseSupported("{}"))
        assertNull(CompatRules.parseSupported("""{"kernels": []}"""))
        assertNull(CompatRules.parseSupported("not json at all"))
    }

    @Test
    fun `evaluate passes when kernel sums and vermagic all match`() {
        val v = CompatRules.evaluate(
            "6.6.127-android15-test", supported,
            mapOf(CompatRules.WLAN_MODULE to "aaaa", CompatRules.CFG_MODULE to "bbbb"),
            stockVermagic = "vermagic=6.6.127 SMP preempt mod_unload aarch64",
            moduleVermagic = "vermagic=6.6.127 SMP preempt mod_unload aarch64",
        )
        assertTrue(v.ok)
        assertEquals("", v.message)
    }

    @Test
    fun `evaluate fails on an unknown kernel`() {
        val v = CompatRules.evaluate(
            "6.1.0-other", supported,
            mapOf(CompatRules.WLAN_MODULE to "aaaa", CompatRules.CFG_MODULE to "bbbb"),
            stockVermagic = "vm", moduleVermagic = "vm",
        )
        assertFalse(v.ok)
        assertTrue(v.reason.startsWith("Kernel check failed: the phone runs 6.1.0-other"))
        assertTrue(v.message.endsWith("AirDrop mode is disabled to avoid a crash."))
    }

    @Test
    fun `evaluate fails when the stock wlan hash is missing or different`() {
        val missing = CompatRules.evaluate(
            "6.6.127-android15-test", supported,
            mapOf(CompatRules.CFG_MODULE to "bbbb"),
            stockVermagic = "vm", moduleVermagic = "vm",
        )
        assertFalse(missing.ok)
        assertTrue(missing.reason.startsWith("Stock wlan module check failed:"))

        val different = CompatRules.evaluate(
            "6.6.127-android15-test", supported,
            mapOf(CompatRules.WLAN_MODULE to "cccc", CompatRules.CFG_MODULE to "bbbb"),
            stockVermagic = "vm", moduleVermagic = "vm",
        )
        assertFalse(different.ok)
        assertTrue(different.reason.startsWith("Stock wlan module check failed:"))
    }

    @Test
    fun `evaluate fails when the cfg80211 hash is missing or different`() {
        val v = CompatRules.evaluate(
            "6.6.127-android15-test", supported,
            mapOf(CompatRules.WLAN_MODULE to "aaaa", CompatRules.CFG_MODULE to "dddd"),
            stockVermagic = "vm", moduleVermagic = "vm",
        )
        assertFalse(v.ok)
        assertTrue(v.reason.startsWith("cfg80211 check failed:"))
    }

    @Test
    fun `evaluate fails when vermagic is missing or different`() {
        val missing = CompatRules.evaluate(
            "6.6.127-android15-test", supported,
            mapOf(CompatRules.WLAN_MODULE to "aaaa", CompatRules.CFG_MODULE to "bbbb"),
            stockVermagic = "", moduleVermagic = "vermagic=6.6.127",
        )
        assertFalse(missing.ok)
        assertTrue(missing.reason.startsWith("Vermagic check failed:"))

        val different = CompatRules.evaluate(
            "6.6.127-android15-test", supported,
            mapOf(CompatRules.WLAN_MODULE to "aaaa", CompatRules.CFG_MODULE to "bbbb"),
            stockVermagic = "vermagic=6.6.126", moduleVermagic = "vermagic=6.6.127",
        )
        assertFalse(different.ok)
        assertTrue(different.reason.contains("vermagic=6.6.127"))
        assertTrue(different.reason.contains("vermagic=6.6.126"))
    }

    @Test
    fun `parseSupported accepts the real supported json shipped with the repo`() {
        val file = java.io.File("../../kernel/abi/supported.json")
        if (!file.isFile) return // test working dir differs; the fixture above already covers parsing
        val parsed = CompatRules.parseSupported(file.readText())!!
        assertTrue(parsed.kernels.isNotEmpty())
        assertEquals(2, parsed.stockModules.size)
    }

    // ---------------------------------------------------------------- sha256sum parsing

    private val wlanHash = "114c6207acf7ac045a04fba44da0be0f81ae19fc82bb44721c8d5ef103870c54"
    private val cfgHash = "018bf0717287dc04971546935a41afd49112b39abd5abd37b438831008511304"

    /** Same shape as Engine.checkCompat's probe: absolute paths plus the VM= line. */
    private val shaOutput = """
        $wlanHash  /vendor_dlkm/lib/modules/${CompatRules.WLAN_MODULE}
        $cfgHash  /vendor_dlkm/lib/modules/${CompatRules.CFG_MODULE}
        VM=vermagic=6.6.127 SMP preempt mod_unload aarch64
    """.trimIndent()

    private val realSupported = supported.copy(
        stockModules = mapOf(CompatRules.WLAN_MODULE to wlanHash, CompatRules.CFG_MODULE to cfgHash),
    )
    private val vermagic = "6.6.127 SMP preempt mod_unload aarch64"

    @Test
    fun `parseShaSums keys by basename and ignores the vermagic probe`() {
        val sums = CompatRules.parseShaSums(shaOutput)
        assertEquals(2, sums.size)
        assertEquals(wlanHash, sums[CompatRules.WLAN_MODULE])
        assertEquals(cfgHash, sums[CompatRules.CFG_MODULE])
    }

    @Test
    fun `regression full sha256sum output passes evaluate`() {
        // The old caller keyed this map by full path, so evaluate always failed. End to end here.
        val v = CompatRules.evaluate(
            "6.6.127-android15-test", realSupported,
            CompatRules.parseShaSums(shaOutput),
            stockVermagic = vermagic, moduleVermagic = vermagic,
        )
        assertTrue(v.reason, v.ok)
    }

    @Test
    fun `regression missing module fails with that module's message`() {
        val withoutCfg = shaOutput.lines().filterNot { it.contains(CompatRules.CFG_MODULE) }.joinToString("\n")
        val cfgMissing = CompatRules.evaluate(
            "6.6.127-android15-test", realSupported,
            CompatRules.parseShaSums(withoutCfg),
            stockVermagic = vermagic, moduleVermagic = vermagic,
        )
        assertFalse(cfgMissing.ok)
        assertTrue(cfgMissing.reason.startsWith("cfg80211 check failed:"))

        val withoutWlan = shaOutput.lines().filterNot { it.contains(CompatRules.WLAN_MODULE) }.joinToString("\n")
        val wlanMissing = CompatRules.evaluate(
            "6.6.127-android15-test", realSupported,
            CompatRules.parseShaSums(withoutWlan),
            stockVermagic = vermagic, moduleVermagic = vermagic,
        )
        assertFalse(wlanMissing.ok)
        assertTrue(wlanMissing.reason.startsWith("Stock wlan module check failed:"))
    }

    @Test
    fun `parseShaSums skips error lines malformed digests and empty basenames`() {
        val output = """
            VM=vermagic=6.6.127 SMP preempt mod_unload aarch64
            sha256sum: /vendor_dlkm/lib/modules/${CompatRules.WLAN_MODULE}: No such file or directory
            0123456789abcdef  /vendor_dlkm/lib/modules/not-a-digest.ko
            $wlanHash  /vendor_dlkm/lib/modules/${CompatRules.WLAN_MODULE}
            strayline
            ${"0".repeat(64)}  /vendor_dlkm/lib/modules/
        """.trimIndent()
        val sums = CompatRules.parseShaSums(output)
        assertEquals(mapOf(CompatRules.WLAN_MODULE to wlanHash), sums)
    }
}

class PollRulesTest {
    @Test
    fun `state is ON only when awdl and owly are both running`() {
        assertEquals(PollState.ON, PollRules.stateOf("1", "1"))
    }

    @Test
    fun `state is OFF when neither is running`() {
        assertEquals(PollState.OFF, PollRules.stateOf("0", "0"))
        assertEquals(PollState.OFF, PollRules.stateOf(null, null))
        assertEquals(PollState.OFF, PollRules.stateOf("", ""))
    }

    @Test
    fun `awdl without owly is half-on and must be restored`() {
        val state = PollRules.stateOf("1", "0")
        assertEquals(PollState.HALF_ON, state)
        assertTrue(PollRules.needsRestore(state))
        assertFalse(PollRules.needsRestore(PollState.ON))
        assertFalse(PollRules.needsRestore(PollState.OFF))
    }

    @Test
    fun `owly without awdl is off, not half-on`() {
        assertEquals(PollState.OFF, PollRules.stateOf("0", "1"))
        assertFalse(PollRules.needsRestore(PollRules.stateOf("0", "1")))
    }
}

class OnboardingRulesTest {
    @Test
    fun `continue is enabled only with root and a passing compat check`() {
        val ok = OnboardingRules.gate(rootState = true, compatOk = true, bluetoothGranted = true, notificationsGranted = true)
        assertTrue(ok.canContinue)
        assertNull(ok.blockedBy)

        val noRoot = OnboardingRules.gate(rootState = false, compatOk = true, bluetoothGranted = true, notificationsGranted = true)
        assertFalse(noRoot.canContinue)
        assertEquals("root", noRoot.blockedBy)

        val notAsked = OnboardingRules.gate(rootState = null, compatOk = true, bluetoothGranted = true, notificationsGranted = true)
        assertFalse(notAsked.canContinue)
        assertEquals("root", notAsked.blockedBy)

        val badCompat = OnboardingRules.gate(rootState = true, compatOk = false, bluetoothGranted = true, notificationsGranted = true)
        assertFalse(badCompat.canContinue)
        assertEquals("compat", badCompat.blockedBy)
    }

    @Test
    fun `missing permissions warn but do not block continue`() {
        val btMissing = OnboardingRules.gate(rootState = true, compatOk = true, bluetoothGranted = false, notificationsGranted = true)
        assertTrue(btMissing.canContinue)
        assertTrue(btMissing.bluetoothMissing)
        assertFalse(btMissing.notificationsMissing)

        val notifMissing = OnboardingRules.gate(rootState = true, compatOk = true, bluetoothGranted = true, notificationsGranted = false)
        assertTrue(notifMissing.canContinue)
        assertTrue(notifMissing.notificationsMissing)
    }
}
