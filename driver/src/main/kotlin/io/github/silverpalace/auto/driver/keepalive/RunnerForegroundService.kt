package io.github.silverpalace.auto.driver.keepalive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.silverpalace.auto.core.flow.CampaignEngine
import io.github.silverpalace.auto.core.flow.ClockAndSleep
import io.github.silverpalace.auto.core.flow.HandReaderPort
import io.github.silverpalace.auto.core.flow.HumanizedClock
import io.github.silverpalace.auto.core.flow.HumanizedInputPort
import io.github.silverpalace.auto.core.flow.InputPort
import io.github.silverpalace.auto.core.flow.NormalizingScreenOcrPort
import io.github.silverpalace.auto.core.flow.PilotEngine
import io.github.silverpalace.auto.core.flow.RunConfig
import io.github.silverpalace.auto.core.flow.RunLogger
import io.github.silverpalace.auto.core.flow.ScreenOcrPort
import io.github.silverpalace.auto.core.flow.StateStorePort
import io.github.silverpalace.auto.core.flow.StopSignal
import io.github.silverpalace.auto.core.model.CharacterRules
import io.github.silverpalace.auto.core.model.GameState
import io.github.silverpalace.auto.core.model.LayoutNotCalibratedException
import io.github.silverpalace.auto.core.model.LayoutProfile
import io.github.silverpalace.auto.core.model.OcrLine
import io.github.silverpalace.auto.core.model.Point
import io.github.silverpalace.auto.core.model.RecognizedCard
import io.github.silverpalace.auto.core.model.Rect
import io.github.silverpalace.auto.driver.a11y.AccessibilityAutoHealer
import io.github.silverpalace.auto.driver.a11y.GameA11yService
import io.github.silverpalace.auto.driver.capture.ScreenProjectionService
import io.github.silverpalace.auto.driver.capture.toRgbImage
import io.github.silverpalace.auto.driver.ocr.PpOcrV6Engine
import io.github.silverpalace.auto.driver.ocr.PpOcrV6ModelStore
import io.github.silverpalace.auto.driver.privileged.ShizukuBridge
import io.github.silverpalace.auto.vision.HandCardRecognizer
import io.github.silverpalace.auto.vision.HandGeometryProfile
import io.github.silverpalace.auto.vision.HandStabilityPoller
import io.github.silverpalace.auto.vision.MobileRankTemplates
import io.github.silverpalace.auto.vision.RgbImage
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import rikka.shizuku.ShizukuProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Isolated `:runner` process `specialUse` Foreground Service executing Scarlet Gambit automation.
 * Avoids `dataSync` (no Android 15+ 6-hour FGS timeout) and keeps the UI process freely reclaimable.
 */
class RunnerForegroundService : Service() {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "sp-runner-loop") }
    private val stopFlag = AtomicBoolean(false)
    private val runningFlag = AtomicBoolean(false)
    private val thermalGuard = ThermalThrottleGuard()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private var wakeLock: DemandWakeLock? = null
    private var ocrEngine: PpOcrV6Engine? = null
    private var shizukuBridge: ShizukuBridge? = null
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null

    override fun onCreate() {
        super.onCreate()
        wakeLock = DemandWakeLock(this)
        shizukuBridge = ShizukuBridge(this)
        ScreenProjectionService.clearStaleStatusIfInactive(this)
        // Register Shizuku's non-provider binder receiver once on applicationContext so Service teardown never leaks it.
        if (shizukuRequested.compareAndSet(false, true)) {
            runCatching { ShizukuProvider.requestBinderForNonProviderProcess(applicationContext) }
        }
        GameA11yService.onStopCallback = { requestStop("悬浮球停止") }
        registerThermalListener()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always satisfy startForeground() immediately before any branch or early exit.
        startRunnerForeground(if (runningFlag.get()) "运行中" else "待命")
        when (intent?.action) {
            ACTION_STOP -> {
                writeStopFlag(this)
                requestStop("收到停止指令")
            }
            ACTION_START -> {
                clearStopFlag(this)
                val config = RunConfig(
                    enhanced = intent.getBooleanExtra(EXTRA_ENHANCED, true),
                    verifySelection = intent.getBooleanExtra(EXTRA_VERIFY_SELECTION, true),
                    claimRewards = intent.getBooleanExtra(EXTRA_CLAIM_REWARDS, true),
                    oneCharacter = intent.getBooleanExtra(EXTRA_ONE_CHARACTER, false),
                    kuratiFlush = intent.getBooleanExtra(EXTRA_KURATI_FLUSH, false),
                )
                startCampaign(config)
            }
        }
        return START_NOT_STICKY
    }

    private fun startRunnerForeground(status: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "红藤秘弈自动化", NotificationManager.IMPORTANCE_LOW),
            )
        }
        val stopIntent = Intent(this, RunnerForegroundService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("白银之城 · 红藤秘弈")
            .setContentText(status)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stopPending).build())
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCampaign(config: RunConfig) {
        if (!runningFlag.compareAndSet(false, true)) {
            appendLog("任务已在运行中")
            return
        }
        stopFlag.set(false)
        updateRunningState(true)
        wakeLock?.setActive(true)
        GameA11yService.instance?.overlay?.show("准备中…")
        startRunnerForeground("红藤秘弈运行中")

        worker.execute {
            try {
                val isStopped = {
                    stopFlag.get() || File(filesDir, STOP_FLAG_FILE).exists()
                }
                val targetDir = PpOcrV6ModelStore.modelDir(filesDir)
                if (!PpOcrV6ModelStore.isBundleUpToDate(targetDir)) {
                    appendLog("正在释放内置 PP-OCRv6 模型…")
                }
                val modelDir = PpOcrV6ModelStore.ensureReady(this)
                if (modelDir == null) {
                    appendLog("STOP 缺少 PP-OCRv6 模型文件: ${targetDir.absolutePath}")
                    return@execute
                }
                if (!ScreenProjectionService.isActive() && !GameA11yService.isConnected()) {
                    if (AccessibilityAutoHealer.hasWriteSecureSettings(this)) {
                        AccessibilityAutoHealer.setAutoHealEnabled(this, true)
                        AccessibilityAutoHealer.restoreIfNeeded(this)
                        val waitStart = SystemClock.uptimeMillis()
                        while (!isStopped() &&
                            !ScreenProjectionService.isActive() &&
                            !GameA11yService.isConnected() &&
                            SystemClock.uptimeMillis() - waitStart < 6_000L
                        ) {
                            SystemClock.sleep(300L)
                        }
                    }
                    if (!ScreenProjectionService.isActive() && !GameA11yService.isConnected()) {
                        appendLog("STOP 未开启无障碍服务且未开启录屏，请先在设置中开启无障碍")
                        return@execute
                    }
                }
                GameA11yService.instance?.overlay?.show("等待白银之城…")

                var latestFrame: RgbImage? = null
                var latestFrameAtMs = 0L
                var latestFrameSrc = "none"
                val frameProviderWithSource: () -> Pair<RgbImage?, String> = {
                    val (frame, src) = captureCurrentFrameWithSource()
                    if (frame != null) {
                        latestFrame = frame
                        latestFrameAtMs = SystemClock.uptimeMillis()
                        latestFrameSrc = src
                    }
                    frame to src
                }
                val frameProvider: () -> RgbImage? = { frameProviderWithSource().first }
                val cachedFrameProvider: () -> RgbImage? = { latestFrame ?: frameProvider() }
                var probe: RgbImage? = null
                var profiles = selectProfiles(null)
                var lastSize = "unknown"
                var loggedWait = false
                val waitDeadline = SystemClock.uptimeMillis() + 90_000L
                while (!isStopped()) {
                    val frame = frameProvider()
                    if (frame != null) {
                        probe = frame
                        lastSize = "${frame.width}x${frame.height}"
                        profiles = selectProfiles(frame)
                        if (profiles.second.calibrated) break
                    }
                    if (!loggedWait) {
                        appendLog("等待进入白银之城横屏界面（2688×1216 / 2340×1080）…")
                        loggedWait = true
                    }
                    if (SystemClock.uptimeMillis() >= waitDeadline) {
                        throw LayoutNotCalibratedException("resolution $lastSize")
                    }
                    SystemClock.sleep(1_000L)
                }
                if (isStopped()) {
                    appendLog("停止信号触发")
                    return@execute
                }
                val (layout, handGeometry) = profiles
                if (probe == null || !handGeometry.calibrated) {
                    throw LayoutNotCalibratedException("resolution $lastSize")
                }
                GameA11yService.instance?.overlay?.updateStatus("红藤运行中")
                val engine = PpOcrV6Engine(modelDir, cachedFrameProvider, detLimitSideLen = 1280, intraOpThreads = 6).also { ocrEngine = it }
                if (!engine.hasModels()) {
                    appendLog("STOP 缺少 PP-OCRv6 模型文件: ${modelDir.absolutePath}")
                    return@execute
                }
                val recognizer = HandCardRecognizer(
                    handGeometry,
                    MobileRankTemplates.loadScaled(handGeometry.glyphWidth, handGeometry.glyphHeight),
                )
                val rawOcrPort = object : ScreenOcrPort by engine {
                    override fun readFullScreen(): List<OcrLine> {
                        val t0 = SystemClock.uptimeMillis()
                        val (frame, src) = frameProviderWithSource()
                        if (frame == null) return emptyList()
                        val t1 = SystemClock.uptimeMillis()
                        val pillBounds = GameA11yService.instance?.overlay?.currentBounds()
                        val lines = engine.readFullScreen().filterNot { line ->
                            val overlapsPill = pillBounds != null &&
                                line.cx in pillBounds.left..pillBounds.right &&
                                line.cy in pillBounds.top..pillBounds.bottom
                            overlapsPill ||
                                "UID" in line.text.uppercase(Locale.ROOT) ||
                                (line.cx < layout.uidCornerMaxX && line.cy > layout.uidCornerMinY)
                        }
                        val t2 = SystemClock.uptimeMillis()
                        appendLog("[perf] full cap=${t1 - t0}ms ocr=${t2 - t1}ms src=$src lines=${lines.size}")
                        return lines
                    }

                    override fun readNumber(region: Rect, freshFrame: Boolean): Int? {
                        if (freshFrame) frameProvider() ?: return null
                        return engine.readNumber(region, freshFrame)
                    }

                    override fun readMoney(freshFrame: Boolean): Int? {
                        if (freshFrame) frameProvider() ?: return null
                        val rect = layout.requireRect(layout.moneyRect, "moneyRect")
                        return engine.readMoneyInRect(rect)
                            ?: layout.moneyFallbackRect?.let { engine.readMoneyInRect(it) }
                    }

                    override fun readShopPrice(slotCenter: Point): Int? {
                        val sl = layout.requireValue(layout.shopSlots, "shopSlots")
                        val off = sl.priceCropOffset
                        return engine.readPriceInRect(
                            Rect(slotCenter.x + off.left, slotCenter.y + off.top, slotCenter.x + off.right, slotCenter.y + off.bottom),
                        )
                    }

                    override fun readSellPrice(sellBtnCenter: Point): Int? {
                        val kl = layout.requireValue(layout.knowerList, "knowerList")
                        val off = kl.sellPriceCropOffset
                        return engine.readPriceInRect(
                            Rect(sellBtnCenter.x + off.left, sellBtnCenter.y + off.top, sellBtnCenter.x + off.right, sellBtnCenter.y + off.bottom),
                        )
                    }
                }
                val ocrPort: ScreenOcrPort = NormalizingScreenOcrPort(rawOcrPort)
                val rawInput = object : InputPort {
                    override fun tap(x: Int, y: Int, holdMs: Long) {
                        val shizuku = shizukuBridge
                        if (shizuku != null && shizuku.ensureConnected(1_500L) && shizuku.tap(x, y, holdMs)) {
                            return
                        }
                        val a11y = GameA11yService.instance
                        check(a11y != null && a11y.dispatchTap(x, y, holdMs)) {
                            "无可用点击通道（请开启无障碍或 Shizuku）"
                        }
                    }
                }
                val handPort = object : HandReaderPort {
                    override fun readHand(waitStable: Boolean): List<RecognizedCard> {
                        val initial = if (waitStable) {
                            latestFrame
                                ?.takeIf { SystemClock.uptimeMillis() - latestFrameAtMs < 1_500L }
                                ?.let(recognizer::readHand)
                        } else {
                            null
                        }
                        return HandStabilityPoller.poll(
                            waitStable = waitStable,
                            initialCards = initial,
                            sleep = SystemClock::sleep,
                            captureAndRead = {
                                val t0 = SystemClock.uptimeMillis()
                                val (frame, src) = frameProviderWithSource()
                                val t1 = SystemClock.uptimeMillis()
                                val cards = frame?.let(recognizer::readHand).orEmpty()
                                val t2 = SystemClock.uptimeMillis()
                                appendLog("[perf] hand cap=${t1 - t0}ms rec=${t2 - t1}ms src=$src n=${cards.size}")
                                cards
                            },
                        )
                    }

                    override fun verifySelection(desired: List<Int>, before: List<RecognizedCard>): Set<Int>? =
                        scanSelection(before).second

                    override fun scanSelection(before: List<RecognizedCard>): Pair<List<RecognizedCard>, Set<Int>?> {
                        val t0 = SystemClock.uptimeMillis()
                        val (frame, src) = frameProviderWithSource()
                        if (frame == null) return emptyList<RecognizedCard>() to null
                        val t1 = SystemClock.uptimeMillis()
                        val current = recognizer.readHand(frame)
                        val sel = recognizer.checkedSelection(frame, current, before)
                        val t2 = SystemClock.uptimeMillis()
                        appendLog("[perf] scan cap=${t1 - t0}ms rec=${t2 - t1}ms src=$src sel=$sel")
                        return current to sel
                    }
                }
                val logger = object : RunLogger {
                    override fun rawLog(scrubbedMessage: String) {
                        appendLog(scrubbedMessage)
                        GameA11yService.instance?.overlay?.updateStatus(scrubbedMessage.take(18))
                    }
                }
                val baseClock = object : ClockAndSleep {
                    override fun nowMs(): Long = SystemClock.uptimeMillis()
                    override fun sleepMs(ms: Long) {
                        val extra = thermalGuard.extraSleepMs(nowMs())
                        SystemClock.sleep(ms + extra)
                    }
                }
                val store = JsonStateStore(filesDir, json)
                val stop = object : StopSignal {
                    override fun isStopRequested(): Boolean = isStopped()
                }
                val input = HumanizedInputPort(rawInput)
                val clock = HumanizedClock(baseClock)
                val pilot = PilotEngine(layout, ocrPort, handPort, input, store, stop, clock, logger, config)
                val campaign = CampaignEngine(layout, ocrPort, pilot, input, store, stop, clock, logger, config)
                campaign.run()
            } catch (e: LayoutNotCalibratedException) {
                appendLog("尚未标定移动端坐标: ${e.fieldName}")
            } catch (e: Exception) {
                appendLog("运行中止: ${e::class.simpleName}: ${e.message}")
            } finally {
                clearStopFlag(this)
                ocrEngine?.close()
                ocrEngine = null
                runningFlag.set(false)
                wakeLock?.setActive(false)
                GameA11yService.instance?.overlay?.dismiss()
                updateRunningState(false)
                stopSelf()
            }
        }
    }

    private fun captureCurrentFrameWithSource(): Pair<RgbImage?, String> {
        ScreenProjectionService.instance?.captureLatest()?.let { return it to "proj" }
        val bmp = GameA11yService.instance?.takeGameScreenshot() ?: return null to "none"
        return try {
            bmp.toRgbImage() to "a11y"
        } finally {
            bmp.recycle()
        }
    }

    private fun requestStop(reason: String) {
        stopFlag.set(true)
        appendLog(reason)
        GameA11yService.instance?.overlay?.updateStatus("正在停止…")
        if (!runningFlag.get()) {
            wakeLock?.releaseNow()
            stopSelf()
        }
    }

    private fun registerThermalListener() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val listener = PowerManager.OnThermalStatusChangedListener { status ->
            if (thermalGuard.onThermalStatus(status, SystemClock.uptimeMillis())) {
                appendLog(if (thermalGuard.throttled) "温控降频已启用" else "温控恢复正常")
            }
        }
        thermalListener = listener
        runCatching { pm.addThermalStatusListener(listener) }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!runningFlag.get() && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            ocrEngine?.close()
            ocrEngine = null
        }
    }

    override fun onDestroy() {
        stopFlag.set(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            thermalListener?.let { runCatching { pm.removeThermalStatusListener(it) } }
        }
        ocrEngine?.close()
        shizukuBridge?.disconnect()
        GameA11yService.onStopCallback = null
        wakeLock?.releaseNow()
        worker.shutdown()
        super.onDestroy()
    }

    private fun appendLog(line: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date())
        Log.i(LOG_TAG, line)
        val file = File(filesDir, LOG_FILE)
        runCatching {
            file.appendText("$ts $line\n", Charsets.UTF_8)
            val lines = file.readLines(Charsets.UTF_8)
            if (lines.size > 240) {
                file.writeText(lines.takeLast(160).joinToString("\n") + "\n", Charsets.UTF_8)
            }
        }
    }

    private fun updateRunningState(running: Boolean) {
        runCatching {
            val content = if (running) "running:${Process.myPid()}" else "idle"
            File(filesDir, STATUS_FILE).writeText(content, Charsets.UTF_8)
        }
        getSharedPreferences(PREFS_STATUS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_RUNNING, running)
            .apply()
    }

    private class JsonStateStore(
        private val dir: File,
        private val json: Json,
    ) : StateStorePort {
        private val stateFile = File(dir, "state.json")
        private val charFile = File(dir, "character.json")

        override fun load(): GameState =
            runCatching { json.decodeFromString<GameState>(stateFile.readText(Charsets.UTF_8)) }
                .getOrDefault(GameState())

        override fun save(state: GameState) {
            val tmp = File(dir, "state.tmp")
            tmp.writeText(json.encodeToString(state), Charsets.UTF_8)
            tmp.renameTo(stateFile)
        }

        override fun saveCharacterRules(rules: CharacterRules) {
            charFile.writeText(json.encodeToString(rules), Charsets.UTF_8)
        }

        override fun loadCharacterRules(): CharacterRules? =
            runCatching { json.decodeFromString<CharacterRules>(charFile.readText(Charsets.UTF_8)) }.getOrNull()
    }

    companion object {
        const val ACTION_START = "io.github.silverpalace.auto.action.START_RUNNER"
        const val ACTION_STOP = "io.github.silverpalace.auto.action.STOP_RUNNER"
        const val EXTRA_ENHANCED = "enhanced"
        const val EXTRA_VERIFY_SELECTION = "verify_selection"
        const val EXTRA_CLAIM_REWARDS = "claim_rewards"
        const val EXTRA_ONE_CHARACTER = "one_character"
        const val EXTRA_KURATI_FLUSH = "kurati_flush"
        const val PREFS_STATUS = "sp_runner_status"
        const val KEY_RUNNING = "running"
        const val LOG_FILE = "runner.log"
        private const val LOG_TAG = "SpRunner"
        private const val STATUS_FILE = "runner.status"
        private const val STOP_FLAG_FILE = "runner.stop"
        private const val CHANNEL_ID = "sp_runner"
        private const val NOTIFICATION_ID = 2001
        private val shizukuRequested = AtomicBoolean(false)

        fun isRunning(context: Context): Boolean {
            val raw = runCatching {
                File(context.filesDir, STATUS_FILE).readText(Charsets.UTF_8).trim()
            }.getOrNull() ?: return false
            if (!raw.startsWith("running:")) return false
            val pid = raw.removePrefix("running:").toIntOrNull() ?: return false
            return File("/proc/$pid").isDirectory
        }

        fun writeStopFlag(context: Context) {
            runCatching { File(context.filesDir, STOP_FLAG_FILE).writeText("1", Charsets.UTF_8) }
        }

        fun clearStopFlag(context: Context) {
            runCatching { File(context.filesDir, STOP_FLAG_FILE).delete() }
        }

        fun selectProfiles(frame: RgbImage?): Pair<LayoutProfile, HandGeometryProfile> = when {
            frame != null && frame.width == 2688 && frame.height == 1216 ->
                LayoutProfile.ANDROID_2688x1216 to HandGeometryProfile.ANDROID_2688x1216
            frame != null && frame.width == 2340 && frame.height == 1080 ->
                LayoutProfile.ANDROID_2340x1080 to HandGeometryProfile.ANDROID_2340x1080
            else -> LayoutProfile.UNCONFIGURED to HandGeometryProfile.UNCONFIGURED
        }
    }
}
