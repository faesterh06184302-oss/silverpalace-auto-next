package io.github.silverpalace.auto.driver

import android.content.pm.PackageInstaller
import io.github.silverpalace.auto.driver.a11y.HealAction
import io.github.silverpalace.auto.driver.a11y.HealScheduler
import io.github.silverpalace.auto.driver.keepalive.DeviceSettingsNavigator
import io.github.silverpalace.auto.driver.keepalive.RunnerForegroundService
import io.github.silverpalace.auto.driver.keepalive.ThermalThrottleGuard
import io.github.silverpalace.auto.driver.ocr.PpOcrV6Engine
import io.github.silverpalace.auto.driver.ocr.PpOcrV6ModelStore
import io.github.silverpalace.auto.core.model.LayoutProfile
import io.github.silverpalace.auto.vision.HandGeometryProfile
import io.github.silverpalace.auto.vision.RgbImage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

class DriverPolicyTests {
    @Test
    fun healSchedulerEnablesCyclesAndBacksOff() {
        val pkg = "io.github.silverpalace.auto"
        val svc = "$pkg.driver.a11y.GameA11yService"
        val component = "$pkg/$svc"
        val other = "com.example.helper/.SampleService"
        val scheduler = HealScheduler(component)

        assertEquals(
            HealAction.ENABLE,
            scheduler.decide(true, true, other, serviceActive = false, uptimeMs = 0L),
        )
        assertEquals("$other:$component", scheduler.appendService(other))
        assertEquals(other, scheduler.removeService("$other:$component"))

        // Backoff blocks immediate repeat.
        assertEquals(
            HealAction.SKIP,
            scheduler.decide(true, true, other, serviceActive = false, uptimeMs = 3_000L),
        )
        // Listed but unbound waits for rebindWaitMs before cycling.
        assertEquals(
            HealAction.SKIP,
            scheduler.decide(true, true, component, serviceActive = false, uptimeMs = 11_000L),
        )
        assertEquals(
            HealAction.CYCLE_REBIND,
            scheduler.decide(true, true, component, serviceActive = false, uptimeMs = 22_000L),
        )
        // Stable connection for 60s resets backoff.
        assertEquals(
            HealAction.SKIP,
            scheduler.decide(true, true, component, serviceActive = true, uptimeMs = 25_000L),
        )
        assertEquals(
            HealAction.SKIP,
            scheduler.decide(true, true, component, serviceActive = true, uptimeMs = 86_000L),
        )
        assertEquals(
            HealAction.ENABLE,
            scheduler.decide(true, true, "", serviceActive = false, uptimeMs = 87_000L),
        )
    }

    @Test
    fun thermalThrottleGuardDelaysRecoveryAndIgnoresInvalidStatus() {
        val guard = ThermalThrottleGuard(coolDownWindowMs = 45_000L, throttledExtraDelayMs = 400L)
        assertFalse(guard.onThermalStatus(99, 1_000L))
        assertEquals(0L, guard.extraSleepMs(1_000L))

        assertTrue(guard.onThermalStatus(2, 2_000L))
        assertTrue(guard.throttled)
        assertEquals(400L, guard.extraSleepMs(3_000L))

        // Brief cooling does not release throttling prematurely.
        assertFalse(guard.onThermalStatus(0, 5_000L))
        assertEquals(400L, guard.extraSleepMs(49_999L))
        assertEquals(0L, guard.extraSleepMs(50_000L))
        assertFalse(guard.throttled)
    }

    @Test
    fun deviceSettingsNavigatorClassifiesSideloadSources() {
        assertEquals(
            DeviceSettingsNavigator.SideloadRestriction.NONE,
            DeviceSettingsNavigator.classifyInstallSource(32, PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE),
        )
        assertEquals(
            DeviceSettingsNavigator.SideloadRestriction.MAYBE_RESTRICTED,
            DeviceSettingsNavigator.classifyInstallSource(35, PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE),
        )
        assertEquals(
            DeviceSettingsNavigator.SideloadRestriction.MAYBE_RESTRICTED,
            DeviceSettingsNavigator.classifyInstallSource(35, PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE),
        )
        assertEquals(
            DeviceSettingsNavigator.SideloadRestriction.NONE,
            DeviceSettingsNavigator.classifyInstallSource(35, PackageInstaller.PACKAGE_SOURCE_STORE),
        )
    }

    @Test
    fun ppOcrModelStoreExtractsVerifiesAndSkipsRedundantCopy() {
        val dir = Files.createTempDirectory("sp-ocr-store-ok").toFile()
        try {
            val payloads = mapOf(
                "det.onnx" to "det-model-bytes".toByteArray(Charsets.UTF_8),
                "rec.onnx" to "rec-model-bytes-longer".toByteArray(Charsets.UTF_8),
                "ppocrv6_dict.txt" to "a\nb\nc\n".toByteArray(Charsets.UTF_8),
            )
            val specs = payloads.map { (name, bytes) ->
                PpOcrV6ModelStore.ModelSpec(name, bytes.size.toLong(), sha256Hex(bytes))
            }
            var openCount = 0
            val opener: (String) -> ByteArrayInputStream? = { path ->
                openCount++
                payloads[path.substringAfterLast('/')]?.let(::ByteArrayInputStream)
            }

            assertFalse(PpOcrV6ModelStore.isBundleUpToDate(dir, specs))
            assertTrue(PpOcrV6ModelStore.ensureReady(dir, specs, opener))
            assertEquals(3, openCount)
            assertTrue(PpOcrV6ModelStore.isBundleUpToDate(dir, specs))
            assertTrue(File(dir, PpOcrV6ModelStore.MANIFEST_FILE).isFile)

            assertTrue(PpOcrV6ModelStore.ensureReady(dir, specs, opener))
            assertEquals(3, openCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ppOcrModelStoreRejectsCorruptedAssetWithoutLeavingPartials() {
        val dir = Files.createTempDirectory("sp-ocr-store-bad").toFile()
        try {
            val good = "valid-bytes".toByteArray(Charsets.UTF_8)
            val specs = listOf(
                PpOcrV6ModelStore.ModelSpec("det.onnx", good.size.toLong(), sha256Hex(good)),
            )
            assertThrows(IllegalStateException::class.java) {
                PpOcrV6ModelStore.ensureReady(dir, specs) {
                    ByteArrayInputStream("tamper-byte".toByteArray(Charsets.UTF_8))
                }
            }
            assertFalse(File(dir, "det.onnx.tmp").exists())
            assertFalse(File(dir, "det.onnx").exists())
            assertFalse(PpOcrV6ModelStore.isBundleUpToDate(dir, specs))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ppOcrModelStoreMissingAssetFallsBackToManualFiles() {
        val dir = Files.createTempDirectory("sp-ocr-store-missing").toFile()
        try {
            val specs = listOf(
                PpOcrV6ModelStore.ModelSpec("det.onnx", 10L, "0".repeat(64)),
                PpOcrV6ModelStore.ModelSpec("rec.onnx", 10L, "1".repeat(64)),
            )
            assertFalse(PpOcrV6ModelStore.ensureReady(dir, specs) { null })
            File(dir, "det.onnx").writeBytes(byteArrayOf(1, 2, 3))
            File(dir, "rec.onnx").writeBytes(byteArrayOf(4, 5, 6))
            assertTrue(PpOcrV6ModelStore.ensureReady(dir, specs) { null })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ppOcrUnclipPaddingMatchesDbNetFormula() {
        assertEquals(10, PpOcrV6Engine.unclipPadding(80, 14))
        assertEquals(2, PpOcrV6Engine.unclipPadding(2, 2))
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun selectProfilesRecognizesHonorLandscapeResolution() {
        val frame = RgbImage(2340, 1080, IntArray(2340 * 1080))
        val (layout, geometry) = RunnerForegroundService.selectProfiles(frame)
        assertEquals("android-2340x1080", layout.name)
        assertEquals("android-2340x1080", geometry.name)
        assertTrue(geometry.calibrated)

        val portrait = RgbImage(1080, 2340, IntArray(1080 * 2340))
        val (unknownLayout, unknownGeometry) = RunnerForegroundService.selectProfiles(portrait)
        assertEquals(LayoutProfile.UNCONFIGURED, unknownLayout)
        assertEquals(HandGeometryProfile.UNCONFIGURED, unknownGeometry)
    }

}
