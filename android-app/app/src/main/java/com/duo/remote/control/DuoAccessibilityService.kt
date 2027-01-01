package com.duo.remote.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.util.DisplayMetrics
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Rock-Solid Android Remote Touch, Live Continuous Drag/Swipe, Long-Press, Scroll, Key & Nav Service.
 *
 * - Runs all Accessibility API calls safely on the Main Looper.
 * - Normal clicks (< 420ms) always dispatch as crisp one-shot taps with explicit non-zero segment.
 * - Live mouse drags use API 26+ continuous strokes (`willContinue` / `continueStroke`) with exact
 *   endpoint tracking (`strokeLastX/Y == exact Path end`) so Android 9 never rejects continuations.
 * - Automatic one-shot fallback if a continuous stroke is ever cancelled mid-gesture.
 */
open class DuoAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "DuoAccessibility"
        private const val LONG_PRESS_START_MS = 150L

        private val MAP_PACKAGE_KEYWORDS = listOf(
            "apps.maps",
            "google.android.apps.maps",
            "google.earth",
            "vietmap",
            "osmand",
            "waze",
            "here.app.maps",
            "organicmaps",
            "mapswithme",
            "autonavi",
            "baidumap",
            "huawei.maps",
            "sygic",
            "navitel",
            "tomtom",
            "komoot",
            "garmin",
            "bando",
            ".maps",
            "mapbox",
            "grab",
            "xanhsm",
            "be.rider"
        )

        private val MAP_NODE_HINTS = listOf(
            "mapview", "map_view", "map_container", "map_frame", "google_map",
            "mapbox", "osmdroid", "leaflet", "glmap", "vietmap", "maps.google", "bản đồ"
        )

        private val MEDIA_SESSION_KEYCODES = setOf(
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_REWIND,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_HEADSETHOOK
        )

        @Volatile
        var instance: DuoAccessibilityService? = null
            private set

        @Volatile
        var isOverlayAttached: Boolean = false
            private set

        @Volatile
        var suppressOverlayWhileAppForeground: Boolean = false
            private set

        fun setAppForeground(inForeground: Boolean) {
            suppressOverlayWhileAppForeground = inForeground
            if (inForeground) {
                instance?.hideOverlayNow()
            }
        }

        @Volatile
        var onForwardForegroundDpad: ((Int) -> Boolean)? = null

        @Volatile
        var onHardwareLearnKeyCaptured: ((Int) -> Boolean)? = null

        @Volatile
        var onCustomSlotKeyPressed: ((String) -> Unit)? = null

        @Volatile
        var onAdjustBrightnessFallback: ((Int) -> Unit)? = null

        @Volatile
        var onToggleAutoRotateFallback: (() -> Unit)? = null

        @Volatile
        var onEditableFocusChanged: ((focused: Boolean, retrigger: Boolean) -> Unit)? = null

        @Volatile
        var onClipboardCaptured: ((text: String) -> Unit)? = null

        private val _enabled = MutableStateFlow(false)
        val isServiceEnabled: StateFlow<Boolean> = _enabled.asStateFlow()

        private val _settingsEnabled = MutableStateFlow(false)
        val isEnabledInSettings: StateFlow<Boolean> = _settingsEnabled.asStateFlow()

        @Volatile
        private var lastSelfHealMs: Long = 0L

        private val upgradeRestoreRunning = java.util.concurrent.atomic.AtomicBoolean(false)

        @Volatile
        private var settingsObserverRegistered: Boolean = false

        private fun readPackageUpdateStamp(context: Context): Pair<Long, Long> {
            return runCatching {
                val pm = context.applicationContext.packageManager
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(
                        context.packageName,
                        android.content.pm.PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(context.packageName, 0)
                }
                val vc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    info.versionCode.toLong()
                }
                info.lastUpdateTime to vc
            }.getOrDefault(0L to 0L)
        }

        fun hasWriteSecureSettings(context: Context): Boolean =
            context.applicationContext.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED

        /**
         * Immediately ensures DUO's AccessibilityService is listed in `ENABLED_ACCESSIBILITY_SERVICES`
         * and `ACCESSIBILITY_ENABLED = 1` via `WRITE_SECURE_SETTINGS` without disturbing any other
         * enabled AccessibilityService (e.g., VeloTrans, SteadyKey VN).
         */
        fun enableDirectlyViaSecureSettings(context: Context, forceCycleIfStuck: Boolean = false): Boolean {
            val appCtx = context.applicationContext
            if (!hasWriteSecureSettings(appCtx)) return false
            ensureComponentEnabled(appCtx)
            return runCatching {
                val cr = appCtx.contentResolver
                val prefs = appCtx.getSharedPreferences("duo_perm_prefs", Context.MODE_PRIVATE)
                val canonicalPrimary = "${appCtx.packageName}/${DuoAccessibilityService::class.java.name}"
                val fullList = Settings.Secure.getString(
                    cr,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                val entries = fullList.split(':').map { it.trim() }.filter { it.isNotEmpty() }
                val alreadyListed = entries.any { isDuoAccessibilityEntry(it, appCtx.packageName) }
                val withoutSelf = entries.filterNot { isDuoAccessibilityEntry(it, appCtx.packageName) }
                val savedRestoreCmp = prefs.getString("a11y_restore_component", null)
                    ?.takeIf { it.isNotBlank() && isDuoAccessibilityEntry(it, appCtx.packageName) }
                val primaryRestore = savedRestoreCmp ?: canonicalPrimary

                if (alreadyListed && forceCycleIfStuck && instance == null) {
                    Settings.Secure.putString(
                        cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        withoutSelf.joinToString(":")
                    )
                    Thread.sleep(260L)
                }
                if (!alreadyListed || (forceCycleIfStuck && instance == null)) {
                    Settings.Secure.putString(
                        cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        (withoutSelf + primaryRestore).distinct().joinToString(":")
                    )
                }
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                refreshSettingsEnabledState(appCtx)
                true
            }.onFailure { err ->
                Log.w(TAG, "enableDirectlyViaSecureSettings failed: ${err.message}")
            }.getOrDefault(false)
        }

        private val DUO_A11Y_CLASS_KEYWORDS = listOf(
            "duoaccessibilityservice",
            "duoaccessibilityrecoveryservice",
            "duoaccessibilitystandbyservice"
        )

        private fun isDuoAccessibilityEntry(entry: String, packageName: String): Boolean {
            val prefix = "${packageName.lowercase(java.util.Locale.ROOT)}/"
            val trimmed = entry.trim().lowercase(java.util.Locale.ROOT)
            return trimmed.startsWith(prefix) && DUO_A11Y_CLASS_KEYWORDS.any { trimmed.contains(it) }
        }

        /**
         * Pure helper for parsing `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` across all OEMs
         * (supports full `pkg/pkg.control.DuoAccessibilityService`, short `pkg/.control.DuoAccessibilityService`,
         * Android 9 recovery slots, and case-insensitive HarmonyOS / MIUI / HyperOS / ColorOS component entries).
         */
        fun isComponentListedInEnabledServices(rawEnabledServices: String?, packageName: String): Boolean {
            if (rawEnabledServices.isNullOrBlank() || packageName.isBlank()) return false
            return rawEnabledServices.split(':').any { entry -> isDuoAccessibilityEntry(entry, packageName) }
        }

        /**
         * Guarantees that `DuoAccessibilityService` component is ENABLED in PackageManager.
         * Protects against the rare case where the OS killed DUO mid-self-heal during the 400ms toggle window.
         */
        fun ensureComponentEnabled(context: Context) {
            val appCtx = context.applicationContext
            val cmp = android.content.ComponentName(appCtx, DuoAccessibilityService::class.java)
            runCatching {
                val pm = appCtx.packageManager
                val state = pm.getComponentEnabledSetting(cmp)
                if (state == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                    state == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                ) {
                    pm.setComponentEnabledSetting(
                        cmp,
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        android.content.pm.PackageManager.DONT_KILL_APP
                    )
                    Log.i(TAG, "Restored DuoAccessibilityService component to ENABLED state")
                }
            }
        }

        /**
         * Registers a live ContentObserver on `ENABLED_ACCESSIBILITY_SERVICES` so every screen and
         * Host connection reacts immediately when the user toggles Accessibility in Android Settings.
         */
        fun startSettingsObserver(context: Context) {
            val appCtx = context.applicationContext
            ensureComponentEnabled(appCtx)
            refreshSettingsEnabledState(appCtx)
            if (settingsObserverRegistered) return
            synchronized(this) {
                if (settingsObserverRegistered) return
                settingsObserverRegistered = true
                runCatching {
                    val obs = object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
                        override fun onChange(selfChange: Boolean) {
                            refreshSettingsEnabledState(appCtx)
                        }
                    }
                    appCtx.contentResolver.registerContentObserver(
                        Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
                        false,
                        obs
                    )
                    appCtx.contentResolver.registerContentObserver(
                        Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED),
                        false,
                        obs
                    )
                }
            }
        }

        fun refreshSettingsEnabledState(context: Context): Boolean {
            val ok = isEnabledInOsSettings(context)
            _settingsEnabled.value = ok
            return ok
        }

        /**
         * Returns true if DUO Accessibility Service is ALREADY toggled ON in Android System Settings
         * (even if Android 9's AccessibilityManagerService is stuck in `CR FGSA DEAD` after an app upgrade,
         * or Huawei HarmonyOS / MIUI delayed binding).
         */
        fun isEnabledInOsSettings(context: Context): Boolean {
            if (instance != null || _enabled.value) return true
            val enabledServices = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
            }.getOrDefault("")
            val matchedSettings = isComponentListedInEnabledServices(enabledServices, context.packageName)
            val matchedManager = if (!matchedSettings) {
                val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE)
                    as? android.view.accessibility.AccessibilityManager
                runCatching {
                    am?.getEnabledAccessibilityServiceList(
                        android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
                    )?.any { it.resolveInfo?.serviceInfo?.packageName == context.packageName } == true
                }.getOrDefault(false)
            } else true
            if (matchedSettings || matchedManager) {
                val (updTime, verCode) = readPackageUpdateStamp(context)
                runCatching {
                    context.getSharedPreferences("duo_perm_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putBoolean("a11y_granted_once", true)
                        .putLong("a11y_last_update_time", updTime)
                        .putLong("a11y_last_version_code", verCode)
                        .apply()
                }
                return true
            }
            return false
        }

        /**
         * Prepares AccessibilityService before an in-app APK upgrade on ALL Android versions
         * (including Huawei HarmonyOS / EMUI which strips sideloaded AccessibilityServices on update).
         * On Android 9 (API <= 28), also performs a clean pre-unbind so AOSP Pie's AMS never deadlocks
         * in `CR FGSA DEAD`. `restoreAfterUpgradeIfNeeded()` automatically re-enables it after upgrade.
         */
        fun prepareCleanUpgradeOnAndroid9(context: Context) {
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences("duo_perm_prefs", Context.MODE_PRIVATE)
            val wasActive = instance != null || isEnabledInOsSettings(appCtx) || prefs.getBoolean("a11y_granted_once", false)
            if (!wasActive) return

            val cr = appCtx.contentResolver
            val fullList = runCatching {
                Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            }.getOrDefault("")
            val entries = fullList.split(':').map { it.trim() }.filter { it.isNotEmpty() }
            val activeDuoEntry = entries.lastOrNull { isDuoAccessibilityEntry(it, appCtx.packageName) }
                ?: "${appCtx.packageName}/${DuoAccessibilityService::class.java.name}"

            runCatching {
                prefs.edit()
                    .putBoolean("a11y_granted_once", true)
                    .putBoolean("a11y_restore_after_update", true)
                    .putString("a11y_restore_component", activeDuoEntry)
                    .commit()
            }

            if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) return
            if (!hasWriteSecureSettings(appCtx)) return
            runCatching {
                val withoutSelf = entries.filterNot { isDuoAccessibilityEntry(it, appCtx.packageName) }
                Settings.Secure.putString(
                    cr,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    withoutSelf.joinToString(":")
                )
                Log.i(TAG, "Android 9 pre-upgrade clean unbind prepared (saved=$activeDuoEntry)")
                Thread.sleep(320L)
            }.onFailure { err ->
                Log.w(TAG, "prepareCleanUpgradeOnAndroid9 failed: ${err.message}")
            }
        }

        /**
         * Restores DUO AccessibilityService after an APK upgrade, reinstall, or device boot on ALL
         * Android / HarmonyOS versions when `WRITE_SECURE_SETTINGS` is granted.
         * Uses staggered verification passes (+450ms, +1800ms, +4400ms) so HarmonyOS 4.x's delayed
         * post-install stripping of `enabled_accessibility_services` is defeated automatically.
         */
        fun restoreAfterUpgradeIfNeeded(
            context: Context,
            fromUpgradeOrBoot: Boolean = true,
            onFinished: (() -> Unit)? = null
        ) {
            val appCtx = context.applicationContext
            val prefs = appCtx.getSharedPreferences("duo_perm_prefs", Context.MODE_PRIVATE)
            val (curUpdateTime, curVersionCode) = readPackageUpdateStamp(appCtx)
            val savedUpdateTime = prefs.getLong("a11y_last_update_time", 0L)
            val savedVersionCode = prefs.getLong("a11y_last_version_code", 0L)
            val packageUpdated = (savedUpdateTime > 0L && curUpdateTime != savedUpdateTime) ||
                (savedVersionCode > 0L && curVersionCode != savedVersionCode)
            val pendingRestore = prefs.getBoolean("a11y_restore_after_update", false)
            val grantedOnce = if (prefs.contains("a11y_granted_once")) {
                prefs.getBoolean("a11y_granted_once", false)
            } else {
                hasWriteSecureSettings(appCtx)
            }

            if (!fromUpgradeOrBoot && !pendingRestore && !packageUpdated) {
                if (isEnabledInOsSettings(appCtx) && instance != null) {
                    prefs.edit()
                        .putLong("a11y_last_update_time", curUpdateTime)
                        .putLong("a11y_last_version_code", curVersionCode)
                        .apply()
                }
                onFinished?.invoke()
                return
            }

            if (!(grantedOnce || pendingRestore) || !hasWriteSecureSettings(appCtx)) {
                onFinished?.invoke()
                return
            }

            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                Handler(Looper.getMainLooper()).postDelayed({
                    attemptSelfHealRebind(appCtx, forceRestoreIfGrantedOnce = true)
                    onFinished?.invoke()
                }, 950L)
                return
            }

            if (!upgradeRestoreRunning.compareAndSet(false, true)) {
                onFinished?.invoke()
                return
            }

            Thread({
                try {
                    val delaysMs = if (fromUpgradeOrBoot) {
                        longArrayOf(450L, 1650L, 2600L)
                    } else {
                        longArrayOf(150L, 1500L, 2200L)
                    }
                    for ((idx, delayMs) in delaysMs.withIndex()) {
                        Thread.sleep(delayMs)
                        val listed = isEnabledInOsSettings(appCtx)
                        val connected = instance != null
                        if (!listed || !connected) {
                            Log.i(
                                TAG,
                                "Auto-restoring DUO AccessibilityService after upgrade (pass=${idx + 1}, listed=$listed, connected=$connected)"
                            )
                            enableDirectlyViaSecureSettings(appCtx, forceCycleIfStuck = (idx > 0))
                        } else if (idx >= 1) {
                            // Confirmed bound & listed after HarmonyOS post-install window
                            break
                        }
                    }
                    if (instance != null || isEnabledInOsSettings(appCtx)) {
                        prefs.edit()
                            .putBoolean("a11y_granted_once", true)
                            .putBoolean("a11y_restore_after_update", false)
                            .putLong("a11y_last_update_time", curUpdateTime)
                            .putLong("a11y_last_version_code", curVersionCode)
                            .apply()
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "restoreAfterUpgradeIfNeeded failed: ${t.message}")
                } finally {
                    upgradeRestoreRunning.set(false)
                    onFinished?.invoke()
                }
            }, "duo-a11y-upgrade-restore").apply {
                isDaemon = true
                start()
            }
        }

        /**
         * Revives a stuck AccessibilityService binding (e.g. Android 9 `CR FGSA DEAD` after an APK update,
         * or Huawei HarmonyOS stripping `enabled_accessibility_services` after an update)
         * WITHOUT EVER disabling the primary `DuoAccessibilityService` component in PackageManager!
         */
        fun attemptSelfHealRebind(context: Context, forceRestoreIfGrantedOnce: Boolean = false): Boolean {
            val appCtx = context.applicationContext
            ensureComponentEnabled(appCtx)
            refreshSettingsEnabledState(appCtx)
            if (instance != null) return true
            val prefs = appCtx.getSharedPreferences("duo_perm_prefs", Context.MODE_PRIVATE)
            val pendingRestore = prefs.getBoolean("a11y_restore_after_update", false)
            val (curUpdateTime, curVersionCode) = readPackageUpdateStamp(appCtx)
            val savedUpdateTime = prefs.getLong("a11y_last_update_time", 0L)
            val savedVersionCode = prefs.getLong("a11y_last_version_code", 0L)
            val packageUpdated = (savedUpdateTime > 0L && curUpdateTime != savedUpdateTime) ||
                (savedVersionCode > 0L && curVersionCode != savedVersionCode)
            val grantedOnce = prefs.getBoolean("a11y_granted_once", false)
            val allowRestoreWhenUnlisted = pendingRestore ||
                (grantedOnce && (packageUpdated || forceRestoreIfGrantedOnce))
            if (!allowRestoreWhenUnlisted && !isEnabledInOsSettings(appCtx)) return false
            val now = System.currentTimeMillis()
            if (now - lastSelfHealMs < 10_000L) return false
            if (!hasWriteSecureSettings(appCtx)) return false
            lastSelfHealMs = now

            Thread({
                runCatching {
                    val cr = appCtx.contentResolver
                    val pm = appCtx.packageManager
                    val fullList = Settings.Secure.getString(
                        cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                    ).orEmpty()
                    val canonicalPrimary = "${appCtx.packageName}/${DuoAccessibilityService::class.java.name}"
                    val entries = fullList.split(':').map { it.trim() }.filter { it.isNotEmpty() }
                    val withoutSelf = entries.filterNot { isDuoAccessibilityEntry(it, appCtx.packageName) }
                    val savedRestoreCmp = prefs.getString("a11y_restore_component", null)
                        ?.takeIf { it.isNotBlank() && isDuoAccessibilityEntry(it, appCtx.packageName) }
                    val primaryRestore = savedRestoreCmp ?: canonicalPrimary

                    Log.i(TAG, "Self-healing stuck AccessibilityService binding via WRITE_SECURE_SETTINGS (sdk=${Build.VERSION.SDK_INT})...")
                    Settings.Secure.putString(
                        cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        withoutSelf.joinToString(":")
                    )
                    Thread.sleep(260L)
                    Settings.Secure.putString(
                        cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                        (withoutSelf + primaryRestore).joinToString(":")
                    )
                    Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)

                    // Wait up to 900ms for normal bind
                    var waited = 0L
                    while (instance == null && waited < 900L) {
                        Thread.sleep(100L)
                        waited += 100L
                    }

                    // Phase 2: Android 9 (API <= 28) CR FGSA DEAD permanent mBindingServices deadlock recovery!
                    if (instance == null && Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                        val recoveryCandidates = listOf(
                            DuoAccessibilityRecoveryService::class.java,
                            DuoAccessibilityStandbyService::class.java
                        )
                        for (candidateCls in recoveryCandidates) {
                            if (instance != null) break
                            val cmp = android.content.ComponentName(appCtx, candidateCls)
                            val candidateFlat = "${appCtx.packageName}/${candidateCls.name}"
                            Log.w(
                                TAG,
                                "Android 9 CR FGSA DEAD detected — promoting recovery service ${candidateCls.simpleName}"
                            )
                            val curState = runCatching { pm.getComponentEnabledSetting(cmp) }
                                .getOrDefault(android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                            if (curState == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                                curState == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                            ) {
                                runCatching {
                                    pm.setComponentEnabledSetting(
                                        cmp,
                                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                                        android.content.pm.PackageManager.DONT_KILL_APP
                                    )
                                }
                                Thread.sleep(350L)
                            }
                            val freshList = Settings.Secure.getString(
                                cr,
                                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                            ).orEmpty()
                            val freshOthers = freshList.split(':').map { it.trim() }
                                .filter { it.isNotEmpty() && !isDuoAccessibilityEntry(it, appCtx.packageName) }
                            val merged = (freshOthers + canonicalPrimary + candidateFlat).distinct()
                            Settings.Secure.putString(
                                cr,
                                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                                merged.joinToString(":")
                            )
                            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)

                            var recWait = 0L
                            while (instance == null && recWait < 1400L) {
                                Thread.sleep(100L)
                                recWait += 100L
                            }
                            if (instance != null) {
                                Log.i(TAG, "Android 9 CR FGSA DEAD recovered cleanly via ${candidateCls.simpleName}!")
                                break
                            }
                        }
                    }

                    if (instance != null) {
                        prefs.edit()
                            .putBoolean("a11y_restore_after_update", false)
                            .putLong("a11y_last_update_time", curUpdateTime)
                            .putLong("a11y_last_version_code", curVersionCode)
                            .apply()
                    }
                    refreshSettingsEnabledState(appCtx)
                }.onFailure { err ->
                    Log.w(TAG, "WRITE_SECURE_SETTINGS self-heal failed: ${err.message}")
                }
            }, "duo-a11y-rebind").apply {
                isDaemon = true
                start()
            }
            return true
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    // Active pointer & continuous-stroke state (Main Looper thread only)
    private var pointerDown = false
    private var downX = 0f
    private var downY = 0f
    private var downTimeMs = 0L
    private var latestX = 0f
    private var latestY = 0f
    private var strokeLastX = 0f
    private var strokeLastY = 0f
    private var screenW = 1920f
    private var screenH = 1080f
    private var activeStroke: GestureDescription.StrokeDescription? = null
    private var strokeInFlight = false
    private var pendingRelease = false
    private var continuousWasCancelled = false
    private val activePoints = mutableListOf<Pair<Float, Float>>()

    // 2-finger continuous multi-touch (pinch-zoom / rotate / two-finger gestures)
    private var multiDown = false
    private var multiStroke0: GestureDescription.StrokeDescription? = null
    private var multiStroke1: GestureDescription.StrokeDescription? = null
    private var multiLast0X = 0f
    private var multiLast0Y = 0f
    private var multiLast1X = 0f
    private var multiLast1Y = 0f
    private var multiTarget0X = 0f
    private var multiTarget0Y = 0f
    private var multiTarget1X = 0f
    private var multiTarget1Y = 0f
    private var multiInFlight = false
    private var multiPendingRelease = false

    // Editable focus tracking + remote host keyboard suppression
    private var lastReportedEditable = false
    private var suppressLocalImeActive = false
    private var lastTapCheckX = -1f
    private var lastTapCheckY = -1f
    private val postTapImeCheck1 = Runnable { evaluateEditableFocus(retrigger = true, tapX = lastTapCheckX, tapY = lastTapCheckY) }
    private val postTapImeCheck2 = Runnable { evaluateEditableFocus(retrigger = true, tapX = lastTapCheckX, tapY = lastTapCheckY, onlyIfTrue = true) }

    // Floating KVM Hardware/Software Pointer Overlay (full-screen MATCH_PARENT TYPE_ACCESSIBILITY_OVERLAY -> zero WindowManager relayout stutter!)
    private var cursorView: KvmPointerView? = null
    private var lastCursorNx = 0.5f
    private var lastCursorNy = 0.5f
    private val hideKvmCursorRunnable = Runnable { removeKvmCursorView() }
    private val clearDpadHighlightRunnable = Runnable { clearDpadHighlight() }
    private var dpadFocusRect: Rect? = null
    private var dpadLastPkg: String = ""
    private var lastHoverFocusMs = 0L
    private var lastCursorDrawMs = 0L
    private var lastCursorTimeoutRefreshMs = 0L
    private var cachedWm: WindowManager? = null
    private val isTelevisionDevice: Boolean by lazy {
        val ui = getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager
        ui?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK)
    }
    @Volatile
    private var micMutedState: Boolean? = null
    private var recentsModeActive = false
    private var recentsOpenedAtMs = 0L
    private var lastMapZoomMs = 0L
    private val undoTextHistory = java.util.ArrayDeque<String>()
    private val redoTextHistory = java.util.ArrayDeque<String>()

    // Selection + clipboard capture (works even under Android 10+ background clipboard restrictions!)
    private var lastSelectedText: String = ""
    private var lastSelectedTextTs: Long = 0L
    private var lastTapUpMs: Long = 0L
    private var lastContentImeCheckMs: Long = 0L
    private val postTapImeCheck3 = Runnable { evaluateEditableFocus(retrigger = true, tapX = lastTapCheckX, tapY = lastTapCheckY, onlyIfTrue = true) }

    private val longPressStartRunnable = Runnable {
        if (pointerDown && activeStroke == null && !strokeInFlight) {
            beginContinuousStroke(downX, downY, latestX, latestY, 60L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastSelfHealMs = 0L
        _enabled.value = true
        _settingsEnabled.value = true
        runCatching {
            val (updTime, verCode) = readPackageUpdateStamp(this)
            getSharedPreferences("duo_perm_prefs", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("a11y_granted_once", true)
                .putBoolean("a11y_restore_after_update", false)
                .putLong("a11y_last_update_time", updTime)
                .putLong("a11y_last_version_code", verCode)
                .apply()
        }
        Log.i(TAG, "${this::class.java.simpleName} connected and ready")
        // If primary DuoAccessibilityService bound cleanly (e.g. after reboot), retire any old Android 9 recovery slots
        if (this::class.java == DuoAccessibilityService::class.java &&
            checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            runCatching {
                val cr = contentResolver
                val raw = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                val entries = raw.split(':').map { it.trim() }.filter { it.isNotEmpty() }
                val filtered = entries.filterNot {
                    val lower = it.lowercase(java.util.Locale.ROOT)
                    lower.startsWith("${packageName.lowercase(java.util.Locale.ROOT)}/") &&
                        (lower.contains("duoaccessibilityrecoveryservice") || lower.contains("duoaccessibilitystandbyservice"))
                }
                if (filtered.size != entries.size) {
                    Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, filtered.joinToString(":"))
                }
            }
        }
    }

    override fun onRebind(intent: Intent?) {
        super.onRebind(intent)
        instance = this
        lastSelfHealMs = 0L
        _enabled.value = true
        _settingsEnabled.value = true
        Log.i(TAG, "DuoAccessibilityService rebound and ready")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString().orEmpty().lowercase(java.util.Locale.ROOT)
        val evType = event?.eventType ?: 0
        if (evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg.isNotEmpty() && pkg != dpadLastPkg) {
            dpadLastPkg = pkg
            dpadFocusRect = null
            cursorView?.setDpadFocusRect(null)
        }
        if (recentsModeActive && evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (System.currentTimeMillis() - recentsOpenedAtMs > 550L) {
                val stillInRecents = pkg.contains("systemui") || pkg.contains("launcher") || pkg.contains("launchpad") || pkg.contains("recents") || pkg.contains("miui.home") || pkg.contains("home")
                if (pkg.isNotEmpty() && !stillInRecents) {
                    recentsModeActive = false
                }
            }
        }
        // Track highlighted selection text so Copy/Cut on Android 10+ background ALWAYS syncs to Host!
        if (evType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) {
            val src = event?.source
            val extracted = extractSelectedText(src) ?: extractSelectedText(findActiveEditableNode())
            if (!extracted.isNullOrEmpty()) {
                lastSelectedText = extracted
                lastSelectedTextTs = System.currentTimeMillis()
            }
        }
        // Detect user tapping native Android floating "Copy / Sao chép / Cut / Cắt" toolbar buttons
        if (evType == AccessibilityEvent.TYPE_VIEW_CLICKED) {
            val label = ((event?.text?.joinToString(" ") ?: "") + " " + (event?.contentDescription?.toString() ?: ""))
                .trim()
                .lowercase(java.util.Locale.ROOT)
            if (label == "copy" || label == "sao chép" || label == "chép" ||
                label == "cut" || label == "cắt" ||
                label.contains("sao chép") || label.startsWith("copy") || label.startsWith("cut")
            ) {
                val snap = if (System.currentTimeMillis() - lastSelectedTextTs < 15_000L) lastSelectedText else ""
                mainHandler.postDelayed({ captureAndEmitClipboard(snap) }, 70L)
                mainHandler.postDelayed({ captureAndEmitClipboard(snap) }, 220L)
            }
        }
        if (onEditableFocusChanged != null) {
            if (evType == AccessibilityEvent.TYPE_VIEW_FOCUSED ||
                evType == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                evType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED ||
                evType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
            ) {
                val srcEditable = runCatching { isNodeEditableLike(event?.source) }.getOrDefault(false)
                if (srcEditable && (evType == AccessibilityEvent.TYPE_VIEW_CLICKED || evType == AccessibilityEvent.TYPE_VIEW_FOCUSED)) {
                    lastReportedEditable = true
                    onEditableFocusChanged?.invoke(true, true)
                } else {
                    evaluateEditableFocus(retrigger = evType == AccessibilityEvent.TYPE_VIEW_CLICKED)
                }
            } else if (evType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                val now = System.currentTimeMillis()
                if (now - lastTapUpMs < 1500L && now - lastContentImeCheckMs > 160L) {
                    lastContentImeCheckMs = now
                    evaluateEditableFocus(retrigger = true, onlyIfTrue = true)
                }
            }
        }
    }

    private fun extractSelectedText(node: AccessibilityNodeInfo?): String? {
        if (node == null) return null
        return runCatching {
            val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
            if (isHint) return@runCatching null
            val txt = node.text?.toString() ?: return@runCatching null
            val s = node.textSelectionStart
            val e = node.textSelectionEnd
            if (s in 0..txt.length && e in 0..txt.length && e != s) {
                txt.substring(minOf(s, e), maxOf(s, e))
            } else {
                null
            }
        }.getOrNull()
    }

    fun writeClipboard(text: String) {
        if (text.isEmpty()) return
        mainHandler.post {
            runCatching {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("duo_sync", text))
            }
        }
    }

    private fun readClipboardSafe(): String? {
        return runCatching {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    private fun captureAndEmitClipboard(fallbackText: String = "") {
        val text = readClipboardSafe() ?: fallbackText.takeIf { it.isNotEmpty() } ?: return
        onClipboardCaptured?.invoke(text)
    }

    fun setSuppressLocalIme(suppress: Boolean) {
        mainHandler.post {
            if (suppressLocalImeActive == suppress) return@post
            suppressLocalImeActive = suppress
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching {
                    softKeyboardController.showMode = if (suppress) {
                        SHOW_MODE_HIDDEN
                    } else {
                        SHOW_MODE_AUTO
                    }
                }.onFailure {
                    Log.w(TAG, "setSuppressLocalIme($suppress) failed: ${it.message}")
                }
            }
        }
    }

    fun queryEditableFocusNow() {
        mainHandler.post {
            evaluateEditableFocus(retrigger = true)
        }
    }

    private fun isNodeEditableLike(node: AccessibilityNodeInfo?): Boolean {
        if (node == null || !node.isVisibleToUser || !node.isEnabled) return false
        if (node.isEditable) return true
        val cls = node.className?.toString().orEmpty()
        if (cls.contains("EditText", ignoreCase = true) ||
            cls.contains("AutoComplete", ignoreCase = true) ||
            cls.contains("SearchView", ignoreCase = true)
        ) {
            return true
        }
        if (node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }) return true
        return false
    }

    private fun isEditableNodeAt(px: Float, py: Float): Boolean {
        if (px < 0f || py < 0f) return false
        val ix = px.toInt()
        val iy = py.toInt()
        val rect = Rect()
        var found = false

        fun scan(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16 || found) return
            node.getBoundsInScreen(rect)
            val hasBounds = rect.width() > 0 && rect.height() > 0
            val contains = hasBounds && rect.contains(ix, iy)
            if (contains && isNodeEditableLike(node)) {
                found = true
                return
            }
            if (hasBounds && !contains) return
            for (i in 0 until node.childCount) {
                scan(node.getChild(i), depth + 1)
                if (found) return
            }
        }

        val winList = runCatching { windows }.getOrNull()
        if (!winList.isNullOrEmpty()) {
            for (win in winList.sortedByDescending { it.layer }) {
                if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY ||
                    win.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                ) continue
                scan(win.root, 0)
                if (found) return true
            }
        }
        runCatching { scan(rootInActiveWindow, 0) }
        return found
    }

    private fun evaluateEditableFocus(
        retrigger: Boolean = false,
        tapX: Float = -1f,
        tapY: Float = -1f,
        onlyIfTrue: Boolean = false
    ) {
        val cb = onEditableFocusChanged ?: return
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        val imeWindowVisible = runCatching {
            windows?.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } == true
        }.getOrDefault(false)
        val isEditable = isNodeEditableLike(focused) || imeWindowVisible || (tapX >= 0f && isEditableNodeAt(tapX, tapY))
        if (onlyIfTrue && !isEditable) return
        if (isEditable != lastReportedEditable || (isEditable && retrigger)) {
            lastReportedEditable = isEditable
            cb.invoke(isEditable, isEditable && retrigger)
        }
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event != null && event.action == KeyEvent.ACTION_DOWN) {
            val cb = onHardwareLearnKeyCaptured
            if (cb != null && cb.invoke(event.keyCode)) {
                return true
            }
        }
        return super.onKeyEvent(event)
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        if (suppressLocalImeActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { softKeyboardController.showMode = SHOW_MODE_AUTO }
            suppressLocalImeActive = false
        }
        mainHandler.removeCallbacksAndMessages(null)
        removeKvmCursorView()
        if (instance === this) instance = null
        _enabled.value = instance != null
        Log.i(TAG, "${this::class.java.simpleName} unbound cleanly")
        return false
    }

    override fun onDestroy() {
        super.onDestroy()
        if (suppressLocalImeActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching { softKeyboardController.showMode = SHOW_MODE_AUTO }
            suppressLocalImeActive = false
        }
        mainHandler.removeCallbacksAndMessages(null)
        removeKvmCursorView()
        if (instance === this) instance = null
        _enabled.value = instance != null
        Log.i(TAG, "${this::class.java.simpleName} destroyed")
    }

    fun hideOverlayNow() {
        mainHandler.post { removeKvmCursorView() }
    }

    fun updateKvmCursor(
        visible: Boolean,
        nx: Float,
        ny: Float,
        scale: Float = 1f,
        shape: String = "crosshair",
        pressed: Boolean = false,
        clickPulse: String = ""
    ) {
        mainHandler.post {
            if (!visible || suppressOverlayWhileAppForeground) {
                mainHandler.removeCallbacks(hideKvmCursorRunnable)
                removeKvmCursorView()
                return@post
            }
            val nowMs = System.currentTimeMillis()
            val minIntervalMs = if (isTelevisionDevice) 24L else 14L
            if (cursorView != null && clickPulse.isEmpty() && nowMs - lastCursorDrawMs < minIntervalMs) {
                return@post
            }
            lastCursorDrawMs = nowMs
            lastCursorNx = nx.coerceIn(0f, 1f)
            lastCursorNy = ny.coerceIn(0f, 1f)
            val (w, h) = screenSize()
            val px = lastCursorNx * (w - 1f)
            val py = lastCursorNy * (h - 1f)
            val wm = cachedWm ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { cachedWm = it }

            if (cursorView == null) {
                runCatching {
                    val lp = WindowManager.LayoutParams(
                        w.toInt().coerceAtLeast(1),
                        h.toInt().coerceAtLeast(1),
                        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSLUCENT
                    ).apply {
                        gravity = Gravity.TOP or Gravity.START
                        x = 0
                        y = 0
                    }
                    val v = KvmPointerView(this)
                    v.setPointer(true, px, py, scale, shape, pressed, clickPulse)
                    wm.addView(v, lp)
                    cursorView = v
                    isOverlayAttached = true
                }.onFailure {
                    isOverlayAttached = false
                    Log.w(TAG, "Failed to attach KVM cursor overlay: ${it.message}")
                }
            } else {
                cursorView?.let { v ->
                    if (v.visibility != View.VISIBLE) v.visibility = View.VISIBLE
                    v.setPointer(true, px, py, scale, shape, pressed, clickPulse)
                }
            }
            if (nowMs - lastCursorTimeoutRefreshMs > 2500L) {
                lastCursorTimeoutRefreshMs = nowMs
                mainHandler.removeCallbacks(hideKvmCursorRunnable)
                mainHandler.postDelayed(hideKvmCursorRunnable, 120_000L)
            }
            // On Android TV (MiTV-MOEU0 etc.), update accessibility focus under mouse pointer (no ADB required!)
            if (isTelevisionDevice && nowMs - lastHoverFocusMs >= 90L) {
                lastHoverFocusMs = nowMs
                focusNodeAt(px, py)
            }
        }
    }

    private fun removeKvmCursorView() {
        isOverlayAttached = false
        val v = cursorView ?: return
        cursorView = null
        v.setPointer(false, -1000f, -1000f)
        runCatching {
            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            wm.removeViewImmediate(v)
        }
    }

    private var cachedScreenW = 0f
    private var cachedScreenH = 0f
    private var cachedScreenTsMs = 0L
    private var lastTouchEffectDrawMs = 0L

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        cachedScreenTsMs = 0L
    }

    private fun screenSize(): Pair<Float, Float> {
        val now = System.currentTimeMillis()
        if (cachedScreenW > 0f && cachedScreenH > 0f && now - cachedScreenTsMs < 1500L) {
            return cachedScreenW to cachedScreenH
        }
        val wm = cachedWm ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { cachedWm = it }
        val dims = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.currentWindowMetrics.bounds
            b.width().toFloat() to b.height().toFloat()
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels.toFloat() to dm.heightPixels.toFloat()
        }
        cachedScreenW = dims.first
        cachedScreenH = dims.second
        cachedScreenTsMs = now
        return dims
    }

    fun handleTouch(action: String, nx: Float, ny: Float) {
        mainHandler.post {
            val (w, h) = screenSize()
            screenW = w
            screenH = h
            val px = (nx.coerceIn(0f, 1f) * (w - 1f)).coerceIn(2f, (w - 3f).coerceAtLeast(2f))
            val py = (ny.coerceIn(0f, 1f) * (h - 1f)).coerceIn(2f, (h - 3f).coerceAtLeast(2f))

            when (action) {
                "down" -> {
                    cursorView?.setTouchEffect(true, px, py)
                    mainHandler.removeCallbacks(longPressStartRunnable)
                    if (activeStroke != null && !strokeInFlight) {
                        finishContinuousStroke(strokeLastX, strokeLastY)
                    }
                    pointerDown = true
                    pendingRelease = false
                    continuousWasCancelled = false
                    downX = px
                    downY = py
                    latestX = px
                    latestY = py
                    downTimeMs = System.currentTimeMillis()
                    activePoints.clear()
                    activePoints.add(px to py)
                    mainHandler.postDelayed(longPressStartRunnable, LONG_PRESS_START_MS)
                }

                "move" -> {
                    if (!pointerDown) return@post
                    val nowMoveMs = System.currentTimeMillis()
                    if (nowMoveMs - lastTouchEffectDrawMs >= 16L) {
                        lastTouchEffectDrawMs = nowMoveMs
                        cursorView?.setTouchEffect(true, px, py)
                    }
                    latestX = px
                    latestY = py
                    val last = activePoints.lastOrNull()
                    if (last == null || hypot((px - last.first).toDouble(), (py - last.second).toDouble()) >= 3.0) {
                        activePoints.add(px to py)
                    }

                    val distFromDown = hypot((px - downX).toDouble(), (py - downY).toDouble())
                    if (activeStroke == null && !strokeInFlight && !continuousWasCancelled && distFromDown >= 6.0) {
                        mainHandler.removeCallbacks(longPressStartRunnable)
                        beginContinuousStroke(downX, downY, px, py, 18L)
                    }
                }

                "up", "cancel" -> {
                    cursorView?.setTouchEffect(false, px, py)
                    mainHandler.removeCallbacks(longPressStartRunnable)
                    latestX = px
                    latestY = py
                    if (!pointerDown && activeStroke == null) return@post
                    pointerDown = false
                    activePoints.add(px to py)

                    // Only scan Accessibility window tree when an Android Host listener actually wants remote IME focus updates!
                    if (action == "up" && onEditableFocusChanged != null) {
                        lastTapUpMs = System.currentTimeMillis()
                        lastTapCheckX = px
                        lastTapCheckY = py
                        mainHandler.removeCallbacks(postTapImeCheck1)
                        mainHandler.removeCallbacks(postTapImeCheck2)
                        mainHandler.removeCallbacks(postTapImeCheck3)
                        mainHandler.postDelayed(postTapImeCheck1, 120L)
                        mainHandler.postDelayed(postTapImeCheck2, 300L)
                        mainHandler.postDelayed(postTapImeCheck3, 560L)
                    }

                    if (activeStroke != null || strokeInFlight) {
                        pendingRelease = true
                        if (!strokeInFlight && activeStroke != null) {
                            finishContinuousStroke(px, py)
                        }
                        return@post
                    }

                    // Either a crisp click/fast flick OR fallback after a cancelled continuous stroke
                    dispatchOneShotFromActivePoints(px, py)
                }
            }
        }
    }

    private fun dispatchOneShotFromActivePoints(endX: Float, endY: Float) {
        val pointsCopy = activePoints.toList()
        activePoints.clear()
        val elapsed = (System.currentTimeMillis() - downTimeMs).coerceIn(45L, 900L)
        val dist = hypot((endX - downX).toDouble(), (endY - downY).toDouble())

        val path = Path()
        if (dist < 14.0 || pointsCopy.size <= 1) {
            // Android TV apps (Leanback / TV Launcher / Settings) often ignore finger-touch gestures;
            // fire direct Accessibility ACTION_CLICK on the node under pointer (NO ADB required!).
            if (isTelevisionDevice && performNodeClickAt(downX, downY)) {
                return
            }
            val tx = (downX + 1f).coerceAtMost(screenW - 2f)
            val ty = (downY + 1f).coerceAtMost(screenH - 2f)
            path.moveTo(downX, downY)
            path.lineTo(tx, ty)
            val tapDuration = if (elapsed > 380L) elapsed.coerceIn(540L, 950L) else 24L
            dispatchOneShotPath(path, tapDuration, fallbackClickX = downX, fallbackClickY = downY)
        } else {
            if (isTelevisionDevice && dist >= 60.0) {
                if (performNodeScrollAt(downX, downY, endX - downX, endY - downY)) {
                    return
                }
            }
            path.moveTo(pointsCopy.first().first, pointsCopy.first().second)
            val step = (pointsCopy.size / 24).coerceAtLeast(1)
            var i = step
            while (i < pointsCopy.size - 1) {
                path.lineTo(pointsCopy[i].first, pointsCopy[i].second)
                i += step
            }
            path.lineTo(pointsCopy.last().first, pointsCopy.last().second)
            dispatchOneShotPath(path, elapsed.coerceIn(75L, 480L))
        }
    }

    private fun beginContinuousStroke(x0: Float, y0: Float, x1: Float, y1: Float, durationMs: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val endX: Float
        val endY: Float
        val path = Path().apply {
            moveTo(x0, y0)
            if (hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()) < 0.5) {
                // Stationary hold: keep exact endpoint identical to start!
                endX = x0
                endY = y0
            } else {
                lineTo(x1, y1)
                endX = x1
                endY = y1
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(16L), true)
        activeStroke = stroke
        // CRITICAL: store exact path end coordinates so continueStroke() matches to 0.0px!
        strokeLastX = endX
        strokeLastY = endY
        strokeInFlight = true
        dispatchContinuousSegment(stroke, isFinal = false)
    }

    private fun continueActiveStroke() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val prev = activeStroke ?: return
        val isFinal = !pointerDown || pendingRelease
        val targetX = latestX
        val targetY = latestY
        val endX: Float
        val endY: Float

        val path = Path().apply {
            moveTo(strokeLastX, strokeLastY)
            if (hypot((targetX - strokeLastX).toDouble(), (targetY - strokeLastY).toDouble()) >= 0.5) {
                lineTo(targetX, targetY)
                endX = targetX
                endY = targetY
            } else {
                // Stationary hold continuation: exact same point, zero drift!
                endX = strokeLastX
                endY = strokeLastY
            }
        }
        val segDur = if (isFinal) 14L else 16L
        val next = runCatching { prev.continueStroke(path, 0L, segDur, !isFinal) }.getOrNull()
        if (next == null) {
            resetStrokeState()
            return
        }
        activeStroke = if (isFinal) null else next
        strokeLastX = endX
        strokeLastY = endY
        strokeInFlight = true
        dispatchContinuousSegment(next, isFinal)
    }

    private fun finishContinuousStroke(endX: Float, endY: Float) {
        latestX = endX
        latestY = endY
        pendingRelease = true
        continueActiveStroke()
    }

    private fun dispatchContinuousSegment(stroke: GestureDescription.StrokeDescription, isFinal: Boolean) {
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val ok = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        mainHandler.post {
                            strokeInFlight = false
                            if (isFinal) {
                                resetStrokeState()
                                activePoints.clear()
                            } else if (activeStroke != null) {
                                continueActiveStroke()
                            }
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        mainHandler.post {
                            Log.w(TAG, "Continuous gesture cancelled (fallback armed)")
                            continuousWasCancelled = true
                            val shouldFallbackNow = !pointerDown && activePoints.isNotEmpty()
                            resetStrokeState()
                            if (shouldFallbackNow) {
                                dispatchOneShotFromActivePoints(latestX, latestY)
                            }
                        }
                    }
                },
                mainHandler
            )
        }.getOrDefault(false)

        if (!ok) {
            Log.w(TAG, "dispatchGesture returned false for continuous segment")
            continuousWasCancelled = true
            resetStrokeState()
        }
    }

    private fun resetStrokeState() {
        activeStroke = null
        strokeInFlight = false
        pendingRelease = false
    }

    /**
     * Native 2-finger continuous multi-touch (pinch-to-zoom, 2-finger pan/rotate)
     * when Android Host controls another Android device.
     */
    fun handleMultiTouch(action: String, x0: Float, y0: Float, x1: Float, y1: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        mainHandler.post {
            val (w, h) = screenSize()
            val p0x = (x0.coerceIn(0f, 1f) * (w - 1f)).coerceIn(2f, (w - 3f).coerceAtLeast(2f))
            val p0y = (y0.coerceIn(0f, 1f) * (h - 1f)).coerceIn(2f, (h - 3f).coerceAtLeast(2f))
            val p1x = (x1.coerceIn(0f, 1f) * (w - 1f)).coerceIn(2f, (w - 3f).coerceAtLeast(2f))
            val p1y = (y1.coerceIn(0f, 1f) * (h - 1f)).coerceIn(2f, (h - 3f).coerceAtLeast(2f))

            when (action) {
                "down" -> {
                    cursorView?.setTouchEffect(true, p0x, p0y)
                    mainHandler.removeCallbacks(longPressStartRunnable)
                    if (pointerDown || activeStroke != null) {
                        pointerDown = false
                        if (activeStroke != null && !strokeInFlight) {
                            finishContinuousStroke(strokeLastX, strokeLastY)
                        } else {
                            resetStrokeState()
                        }
                    }
                    multiDown = true
                    multiPendingRelease = false
                    multiLast0X = p0x; multiLast0Y = p0y
                    multiLast1X = p1x; multiLast1Y = p1y
                    multiTarget0X = p0x; multiTarget0Y = p0y
                    multiTarget1X = p1x; multiTarget1Y = p1y
                    val path0 = Path().apply { moveTo(p0x, p0y) }
                    val path1 = Path().apply { moveTo(p1x, p1y) }
                    val s0 = GestureDescription.StrokeDescription(path0, 0L, 32L, true)
                    val s1 = GestureDescription.StrokeDescription(path1, 0L, 32L, true)
                    multiStroke0 = s0
                    multiStroke1 = s1
                    multiInFlight = true
                    dispatchMultiSegment(s0, s1, isFinal = false)
                }
                "move" -> {
                    if (!multiDown) return@post
                    multiTarget0X = p0x; multiTarget0Y = p0y
                    multiTarget1X = p1x; multiTarget1Y = p1y
                }
                "up", "cancel" -> {
                    if (!multiDown && multiStroke0 == null) return@post
                    multiDown = false
                    multiTarget0X = p0x; multiTarget0Y = p0y
                    multiTarget1X = p1x; multiTarget1Y = p1y
                    multiPendingRelease = true
                    if (!multiInFlight && multiStroke0 != null && multiStroke1 != null) {
                        continueMultiStroke()
                    }
                }
            }
        }
    }

    private fun continueMultiStroke() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val prev0 = multiStroke0 ?: return
        val prev1 = multiStroke1 ?: return
        val isFinal = !multiDown || multiPendingRelease

        val end0X: Float
        val end0Y: Float
        val path0 = Path().apply {
            moveTo(multiLast0X, multiLast0Y)
            if (hypot((multiTarget0X - multiLast0X).toDouble(), (multiTarget0Y - multiLast0Y).toDouble()) >= 0.5) {
                lineTo(multiTarget0X, multiTarget0Y)
                end0X = multiTarget0X; end0Y = multiTarget0Y
            } else {
                end0X = multiLast0X; end0Y = multiLast0Y
            }
        }
        val end1X: Float
        val end1Y: Float
        val path1 = Path().apply {
            moveTo(multiLast1X, multiLast1Y)
            if (hypot((multiTarget1X - multiLast1X).toDouble(), (multiTarget1Y - multiLast1Y).toDouble()) >= 0.5) {
                lineTo(multiTarget1X, multiTarget1Y)
                end1X = multiTarget1X; end1Y = multiTarget1Y
            } else {
                end1X = multiLast1X; end1Y = multiLast1Y
            }
        }
        val dur = if (isFinal) 24L else 30L
        val next0 = runCatching { prev0.continueStroke(path0, 0L, dur, !isFinal) }.getOrNull()
        val next1 = runCatching { prev1.continueStroke(path1, 0L, dur, !isFinal) }.getOrNull()
        if (next0 == null || next1 == null) {
            resetMultiState()
            return
        }
        multiStroke0 = if (isFinal) null else next0
        multiStroke1 = if (isFinal) null else next1
        multiLast0X = end0X; multiLast0Y = end0Y
        multiLast1X = end1X; multiLast1Y = end1Y
        multiInFlight = true
        dispatchMultiSegment(next0, next1, isFinal)
    }

    private fun dispatchMultiSegment(
        s0: GestureDescription.StrokeDescription,
        s1: GestureDescription.StrokeDescription,
        isFinal: Boolean
    ) {
        val gesture = GestureDescription.Builder().addStroke(s0).addStroke(s1).build()
        val ok = runCatching {
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        mainHandler.post {
                            multiInFlight = false
                            if (isFinal) resetMultiState()
                            else if (multiStroke0 != null && multiStroke1 != null) continueMultiStroke()
                        }
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        mainHandler.post { resetMultiState() }
                    }
                },
                mainHandler
            )
        }.getOrDefault(false)
        if (!ok) resetMultiState()
    }

    private fun resetMultiState() {
        multiStroke0 = null
        multiStroke1 = null
        multiInFlight = false
        multiPendingRelease = false
        multiDown = false
    }

    fun handleScroll(dx: Float, dy: Float, nx: Float, ny: Float, allowMapZoom: Boolean = true) {
        mainHandler.post {
            val (w, h) = screenSize()
            val cx = (nx.coerceIn(0.12f, 0.88f) * w)
            val cy = (ny.coerceIn(0.15f, 0.85f) * h)
            if (allowMapZoom && abs(dy) > 0.01f && isMapContextActive()) {
                performMapPinchZoom(cx, cy, zoomIn = dy > 0f, w = w, h = h)
                return@post
            }
            // Scale scroll distance smoothly by wheel notch magnitude * scrollSpeed
            // (1.0 notch at 1.0x default ≈ 13% of viewport ≈ Windows standard 3-line wheel feel)
            val magX = abs(dx).coerceIn(0.25f, 3.5f)
            val magY = abs(dy).coerceIn(0.25f, 3.5f)
            val fracX = (0.12f * magX).coerceIn(0.04f, 0.42f)
            val fracY = (0.13f * magY).coerceIn(0.04f, 0.44f)
            val deltaX = if (abs(dx) > 0.01f) (w * fracX) * if (dx >= 0) 1f else -1f else 0f
            val deltaY = if (abs(dy) > 0.01f) (h * fracY) * if (dy >= 0) 1f else -1f else 0f
            if (deltaX == 0f && deltaY == 0f) return@post
            val endX = (cx + deltaX).coerceIn(20f, w - 20f)
            val endY = (cy + deltaY).coerceIn(20f, h - 20f)
            val durMs = (80L + (maxOf(fracX, fracY) * 160f).toLong()).coerceIn(75L, 155L)
            val path = Path().apply {
                moveTo(cx, cy)
                lineTo(endX, endY)
            }
            dispatchOneShotPath(path, durMs)
        }
    }

    private fun isMapContextActive(): Boolean {
        val activeRoots = mutableListOf<AccessibilityNodeInfo>()
        runCatching {
            windows?.forEach { w ->
                if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    w.root?.let { activeRoots.add(it) }
                }
            }
        }
        if (activeRoots.isEmpty()) {
            runCatching { rootInActiveWindow?.let { activeRoots.add(it) } }
        }
        if (activeRoots.isEmpty()) return false

        for (root in activeRoots) {
            val pkg = root.packageName?.toString()?.lowercase().orEmpty()
            if (pkg.isNotEmpty() && MAP_PACKAGE_KEYWORDS.any { pkg.contains(it) }) {
                return true
            }
            // BFS shallow inspect of visible UI nodes to detect embedded MapViews or Web Maps
            val queue = java.util.ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < 90) {
                val n = queue.removeFirst()
                visited++
                val cls = n.className?.toString()?.lowercase().orEmpty()
                val viewId = n.viewIdResourceName?.lowercase().orEmpty()
                val desc = n.contentDescription?.toString()?.lowercase().orEmpty()
                val txt = n.text?.toString()?.lowercase().orEmpty()
                if (MAP_NODE_HINTS.any { h ->
                        cls.contains(h) || viewId.contains(h) || desc.contains(h) || (txt.length < 160 && txt.contains("maps.google"))
                    }
                ) {
                    return true
                }
                val count = n.childCount.coerceAtMost(24)
                for (i in 0 until count) {
                    n.getChild(i)?.let { queue.add(it) }
                }
            }
        }
        return false
    }

    private fun performMapPinchZoom(cxRaw: Float, cyRaw: Float, zoomIn: Boolean, w: Float, h: Float) {
        val now = System.currentTimeMillis()
        if (now - lastMapZoomMs < 135L) return
        lastMapZoomMs = now

        val minDim = minOf(w, h)
        val near = (minDim * 0.045f).coerceIn(28f, 70f)
        val far = (minDim * 0.19f).coerceIn(120f, 340f)
        val margin = far + 24f
        val cx = cxRaw.coerceIn(margin, (w - margin).coerceAtLeast(margin))
        val cy = cyRaw.coerceIn(margin, (h - margin).coerceAtLeast(margin))

        // 45-degree opposing two-finger diagonal pinch/spread avoids system edge-swipe zones
        val dNear = near * 0.707f
        val dFar = far * 0.707f
        val startOff = if (zoomIn) dNear else dFar
        val endOff = if (zoomIn) dFar else dNear

        val p1 = Path().apply {
            moveTo(cx - startOff, cy - startOff)
            lineTo(cx - endOff, cy - endOff)
        }
        val p2 = Path().apply {
            moveTo(cx + startOff, cy + startOff)
            lineTo(cx + endOff, cy + endOff)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p1, 0L, 145L))
            .addStroke(GestureDescription.StrokeDescription(p2, 0L, 145L))
            .build()
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCancelled(gestureDescription: GestureDescription?) {
                Log.w(TAG, "Map pinch gesture cancelled")
            }
        }, null)
    }

    fun handleSystemAction(action: String) {
        mainHandler.post {
            val ok = when (action) {
                "back" -> {
                    recentsModeActive = false
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
                "home" -> {
                    recentsModeActive = false
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
                "recents" -> {
                    recentsOpenedAtMs = System.currentTimeMillis()
                    recentsModeActive = performGlobalAction(GLOBAL_ACTION_RECENTS)
                    recentsModeActive
                }
                "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
                "power" -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                "take_screenshot" -> {
                    takeSystemScreenshot()
                    true
                }
                "volume_up" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustVolume(AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                    true
                }
                "volume_down" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustVolume(AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                    true
                }
                else -> false
            }
            Log.d(TAG, "System action '$action' -> $ok")
        }
    }

    private fun clearDpadHighlight() {
        dpadFocusRect = null
        cursorView?.setDpadFocusRect(null)
    }

    private fun ensureCursorOverlayAttached(): KvmPointerView? {
        if (suppressOverlayWhileAppForeground) return null
        cursorView?.let { return it }
        val (w, h) = screenSize()
        val px = lastCursorNx * (w - 1f)
        val py = lastCursorNy * (h - 1f)
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return runCatching {
            val lp = WindowManager.LayoutParams(
                w.toInt().coerceAtLeast(1),
                h.toInt().coerceAtLeast(1),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 0
                y = 0
            }
            val v = KvmPointerView(this)
            v.setPointer(false, px, py, 1f, "crosshair")
            wm.addView(v, lp)
            cursorView = v
            isOverlayAttached = true
            v
        }.onFailure {
            isOverlayAttached = false
            Log.w(TAG, "Failed to attach cursor overlay: ${it.message}")
        }.getOrNull()
    }

    private fun showDpadFocusHighlight(rect: Rect) {
        dpadFocusRect = Rect(rect)
        mainHandler.removeCallbacks(clearDpadHighlightRunnable)
        val (w, h) = screenSize()
        lastCursorNx = (rect.centerX() / (w - 1f)).coerceIn(0f, 1f)
        lastCursorNy = (rect.centerY() / (h - 1f)).coerceIn(0f, 1f)
        val v = ensureCursorOverlayAttached()
        v?.setDpadFocusRect(RectF(rect))
        mainHandler.postDelayed(clearDpadHighlightRunnable, 6500L)
    }

    private fun findActiveEditableNode(): AccessibilityNodeInfo? {
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { if (it.isEditable) return it }
        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching { windows.forEach { w -> w.root?.let { roots.add(it) } } }
        rootInActiveWindow?.let { if (roots.none { r -> r == it }) roots.add(it) }
        for (root in roots) {
            findEditableCandidate(root)?.let { return it }
        }
        return findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
    }

    private fun findEditableCandidate(node: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 14) return null
        if (node.isVisibleToUser && node.isEnabled && node.isEditable && node.isFocused) return node
        for (i in 0 until node.childCount) {
            findEditableCandidate(node.getChild(i), depth + 1)?.let { return it }
        }
        if (depth == 0) {
            return findFirstVisibleEditable(node)
        }
        return null
    }

    private fun findFirstVisibleEditable(node: AccessibilityNodeInfo?, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 14) return null
        if (node.isVisibleToUser && node.isEnabled && node.isEditable) return node
        for (i in 0 until node.childCount) {
            findFirstVisibleEditable(node.getChild(i), depth + 1)?.let { return it }
        }
        return null
    }

    fun handleTextInput(text: String) {
        if (text.isEmpty()) return
        handleTextDelta(0, text)
    }

    /**
     * Cursor-aware atomic text replacement for native IME (including Vietnamese Telex/VNI composing):
     * deletes `deleteBefore` chars before caret (or replaces active selection) and inserts `text`,
     * placing the caret cleanly at the end of the inserted text.
     */
    fun handleTextDelta(deleteBefore: Int, text: String) {
        if (deleteBefore <= 0 && text.isEmpty()) return
        mainHandler.post {
            val focused = findActiveEditableNode() ?: return@post
            val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
            val current = if (isHint) "" else (focused.text?.toString() ?: "")
            pushUndoSnapshot(current)

            val rawStart = focused.textSelectionStart
            val rawEnd = focused.textSelectionEnd
            val hasValidSel = rawStart in 0..current.length && rawEnd in 0..current.length
            val selStart = if (hasValidSel) minOf(rawStart, rawEnd) else current.length
            val selEnd = if (hasValidSel) maxOf(rawStart, rawEnd) else current.length

            val replaceStart = if (selEnd > selStart) {
                selStart
            } else {
                (selStart - deleteBefore.coerceAtLeast(0)).coerceAtLeast(0)
            }
            val updated = current.substring(0, replaceStart) + text + current.substring(selEnd)
            val nextCursor = (replaceStart + text.length).coerceIn(0, updated.length)

            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
            }
            if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, nextCursor)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, nextCursor)
                }
                focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            } else if (text.isNotEmpty()) {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val prevClip = cm?.primaryClip
                cm?.setPrimaryClip(ClipData.newPlainText("duo_key", text))
                focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                if (prevClip != null) {
                    mainHandler.postDelayed({ runCatching { cm.setPrimaryClip(prevClip) } }, 120L)
                }
            }
        }
    }

    private fun pushUndoSnapshot(text: String) {
        if (undoTextHistory.peekLast() != text) {
            undoTextHistory.addLast(text)
            while (undoTextHistory.size > 30) undoTextHistory.removeFirst()
            redoTextHistory.clear()
        }
    }

    fun handleSpecialKey(key: String, optionalText: String? = null) {
        mainHandler.post {
            when (key) {
                "Insert", "Back", "Escape" -> {
                    recentsModeActive = false
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
                "EscapeHomeOrRecentsClose" -> {
                    if (isRecentsOverlayLikelyOpen()) {
                        dismissSelectedRecentsApp()
                    } else {
                        recentsModeActive = false
                        performGlobalAction(GLOBAL_ACTION_HOME)
                    }
                }
                "RecentsOpen" -> {
                    recentsOpenedAtMs = System.currentTimeMillis()
                    recentsModeActive = performGlobalAction(GLOBAL_ACTION_RECENTS)
                    if (recentsModeActive) {
                        showFeedbackToast("Đa nhiệm: ← / → chọn · Enter mở · Esc tắt app")
                    }
                }
                "Backspace" -> {
                    val focused = findActiveEditableNode() ?: return@post
                    val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
                    val current = if (isHint) "" else (focused.text?.toString() ?: "")
                    if (current.isNotEmpty()) {
                        pushUndoSnapshot(current)
                        val selStart = focused.textSelectionStart
                        val selEnd = focused.textSelectionEnd
                        val (updated, nextCursor) = when {
                            selStart in 0..current.length && selEnd in 0..current.length && selEnd > selStart -> {
                                (current.substring(0, selStart) + current.substring(selEnd)) to selStart
                            }
                            selStart in 1..current.length -> {
                                (current.substring(0, selStart - 1) + current.substring(selStart)) to (selStart - 1)
                            }
                            else -> current.dropLast(1) to (current.length - 1).coerceAtLeast(0)
                        }
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, updated)
                        }
                        if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                            val selArgs = Bundle().apply {
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, nextCursor)
                                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, nextCursor)
                            }
                            focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
                        }
                    }
                }
                "Enter", "DPadCenter" -> {
                    if (isRecentsOverlayLikelyOpen()) {
                        openSelectedRecentsApp()
                    } else {
                        handleDpadCenterAction()
                    }
                }
                "Space" -> handleTextInput(" ")
                "Tab" -> {
                    val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                    focused?.focusSearch(View.FOCUS_FORWARD)?.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                }
                "Delete" -> {
                    val focused = findActiveEditableNode() ?: return@post
                    val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
                    val current = if (isHint) "" else (focused.text?.toString() ?: "")
                    if (current.isNotEmpty()) {
                        pushUndoSnapshot(current)
                        val args = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                current.dropLast(1)
                            )
                        }
                        focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                    }
                }
                "Copy" -> {
                    val node = findActiveEditableNode() ?: findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                    val preSelected = extractSelectedText(node)
                        ?: if (System.currentTimeMillis() - lastSelectedTextTs < 15_000L) lastSelectedText else ""
                    node?.performAction(AccessibilityNodeInfo.ACTION_COPY)
                    if (preSelected.isNotEmpty()) {
                        writeClipboard(preSelected)
                    }
                    mainHandler.postDelayed({ captureAndEmitClipboard(preSelected) }, 50L)
                    mainHandler.postDelayed({ captureAndEmitClipboard(preSelected) }, 180L)
                    showFeedbackToast("Đã sao chép (Ctrl+C)")
                }
                "Paste" -> {
                    val textOverride = optionalText?.takeIf { it.isNotEmpty() }
                    if (textOverride != null) {
                        writeClipboard(textOverride)
                    }
                    val node = findActiveEditableNode()
                    if (node != null) {
                        val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
                        pushUndoSnapshot(if (isHint) "" else (node.text?.toString() ?: ""))
                        val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                        if (!pasted) {
                            val fallback = textOverride ?: readClipboardSafe()
                            if (!fallback.isNullOrEmpty()) {
                                handleTextDelta(0, fallback)
                            }
                        }
                    }
                }
                "Cut" -> {
                    val node = findActiveEditableNode() ?: findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
                    val preSelected = extractSelectedText(node)
                        ?: if (System.currentTimeMillis() - lastSelectedTextTs < 15_000L) lastSelectedText else ""
                    if (node != null) {
                        val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText
                        pushUndoSnapshot(if (isHint) "" else (node.text?.toString() ?: ""))
                        node.performAction(AccessibilityNodeInfo.ACTION_CUT)
                    }
                    if (preSelected.isNotEmpty()) {
                        writeClipboard(preSelected)
                    }
                    mainHandler.postDelayed({ captureAndEmitClipboard(preSelected) }, 50L)
                    mainHandler.postDelayed({ captureAndEmitClipboard(preSelected) }, 180L)
                    showFeedbackToast("Đã cắt (Ctrl+X)")
                }
                "Undo" -> performUndoAction()
                "Redo" -> performRedoAction()
                "Save" -> clickActionButtonByLabel(listOf("save", "lưu", "done", "xong"), "Lưu (Ctrl+S)")
                "New" -> clickActionButtonByLabel(listOf("new", "create", "tạo", "thêm", "add"), "Tạo mới (Ctrl+N)")
                "OpenFile", "OpenFilesManager" -> openFileManagerOrDownloads()
                "Print" -> triggerPrintOrShare()
                "OpenSettings" -> openAndroidSettings()
                "CloseCurrentApp" -> closeCurrentForegroundApp()
                "SelectAll" -> {
                    val focused = findActiveEditableNode() ?: return@post
                    val len = focused.text?.length ?: 0
                    val args = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
                    }
                    focused.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args)
                }
                "Home" -> {
                    recentsModeActive = false
                    clearDpadHighlight()
                    performGlobalAction(GLOBAL_ACTION_HOME)
                }
                "DPadUp", "ArrowUp" -> performDpadMove(View.FOCUS_UP, KeyEvent.KEYCODE_DPAD_UP, 0f, 1f)
                "DPadDown", "ArrowDown" -> performDpadMove(View.FOCUS_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0f, -1f)
                "DPadLeft", "ArrowLeft" -> {
                    if (isRecentsOverlayLikelyOpen()) {
                        navigateRecentsHorizontal(moveLeft = true)
                    } else {
                        performDpadMove(View.FOCUS_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, 1f, 0f)
                    }
                }
                "DPadRight", "ArrowRight" -> {
                    if (isRecentsOverlayLikelyOpen()) {
                        navigateRecentsHorizontal(moveLeft = false)
                    } else {
                        performDpadMove(View.FOCUS_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, -1f, 0f)
                    }
                }
                "VolumeUp" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                }
                "VolumeDown" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                }
                "VolumeMute" -> {
                    val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
                }
                "MicMuteToggle" -> toggleMicMute()
                "BrightnessDown" -> adjustScreenBrightness(-28)
                "BrightnessUp" -> adjustScreenBrightness(28)
                "ToggleAutoRotate" -> toggleAutoRotate()
                "TakeScreenshot" -> takeSystemScreenshot()
                "VoiceAssist" -> launchVoiceAssistant()
                "MediaPlayPause" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                "MediaStop" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_STOP)
                "MediaNext" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                "MediaPrevious" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                "MediaRewind" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_REWIND)
                "MediaFastForward" -> dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
                "F8", "F9", "F10", "F11", "F12" -> onCustomSlotKeyPressed?.invoke(key)
            }
        }
    }

    private fun isRecentsOverlayLikelyOpen(): Boolean {
        if (!recentsModeActive) return false
        val pkg = rootInActiveWindow?.packageName?.toString().orEmpty().lowercase(java.util.Locale.ROOT)
        if (pkg.isNotEmpty() && !pkg.contains("systemui") && !pkg.contains("launcher") && !pkg.contains("launchpad") && !pkg.contains("recents") && !pkg.contains("miui.home") && !pkg.contains("home")) {
            if (System.currentTimeMillis() - recentsOpenedAtMs > 550L) {
                recentsModeActive = false
                return false
            }
        }
        return true
    }

    private fun navigateRecentsHorizontal(moveLeft: Boolean) {
        val (w, h) = screenSize()
        val startX = if (moveLeft) w * 0.24f else w * 0.76f
        val endX = if (moveLeft) w * 0.76f else w * 0.24f
        val py = h * 0.48f
        val path = Path().apply {
            moveTo(startX, py)
            lineTo(endX, py)
        }
        dispatchOneShotPath(path, 160L)
    }

    private fun openSelectedRecentsApp() {
        recentsModeActive = false
        val a11y = findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        if (a11y != null && a11y.isClickable && a11y.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return
        }
        val (w, h) = screenSize()
        val px = w * 0.50f
        val py = h * 0.50f
        val path = Path().apply {
            moveTo(px, py)
            lineTo(px + 2f, py + 2f)
        }
        dispatchOneShotPath(path, 55L)
    }

    private fun dismissSelectedRecentsApp() {
        val root = rootInActiveWindow
        val closeBtn = findClickableByLabels(root, listOf("close", "dismiss", "xóa", "đóng", "clear"))
        if (closeBtn != null && closeBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            showFeedbackToast("Đã đóng ứng dụng")
            return
        }
        val (w, h) = screenSize()
        val px = w * 0.50f
        val path = Path().apply {
            moveTo(px, h * 0.58f)
            lineTo(px, h * 0.08f)
        }
        dispatchOneShotPath(path, 130L)
        showFeedbackToast("Đã tắt ứng dụng đang chọn")
    }

    private fun performUndoAction() {
        val focused = findActiveEditableNode()
        if (focused != null && undoTextHistory.isNotEmpty()) {
            val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
            val cur = if (isHint) "" else (focused.text?.toString() ?: "")
            val prev = undoTextHistory.removeLast()
            redoTextHistory.addLast(cur)
            while (redoTextHistory.size > 30) redoTextHistory.removeFirst()
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, prev)
            }
            if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                showFeedbackToast("Đã hoàn tác (Ctrl+Z)")
                return
            }
        }
        showFeedbackToast("Hoàn tác (Ctrl+Z)")
    }

    private fun performRedoAction() {
        val focused = findActiveEditableNode()
        if (focused != null && redoTextHistory.isNotEmpty()) {
            val isHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focused.isShowingHintText
            val cur = if (isHint) "" else (focused.text?.toString() ?: "")
            val next = redoTextHistory.removeLast()
            undoTextHistory.addLast(cur)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next)
            }
            if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                showFeedbackToast("Đã làm lại (Ctrl+Y)")
                return
            }
        }
        showFeedbackToast("Làm lại (Ctrl+Y)")
    }

    private fun findClickableByLabels(node: AccessibilityNodeInfo?, labels: List<String>, depth: Int = 0): AccessibilityNodeInfo? {
        if (node == null || depth > 12) return null
        val txt = ((node.text?.toString() ?: "") + " " + (node.contentDescription?.toString() ?: "")).lowercase(java.util.Locale.ROOT)
        if (node.isVisibleToUser && node.isEnabled && node.isClickable && labels.any { txt.contains(it) }) {
            return node
        }
        for (i in 0 until node.childCount) {
            val hit = findClickableByLabels(node.getChild(i), labels, depth + 1)
            if (hit != null) return hit
        }
        return null
    }

    private fun clickActionButtonByLabel(labels: List<String>, fallbackToast: String) {
        val hit = findClickableByLabels(rootInActiveWindow, labels)
        if (hit != null && hit.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            showFeedbackToast(fallbackToast)
            return
        }
        showFeedbackToast(fallbackToast)
    }

    private fun openFileManagerOrDownloads() {
        val candidates = listOf(
            Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(Intent.ACTION_GET_CONTENT).apply {
                type = "*/*"
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        for (i in candidates) {
            if (runCatching { startActivity(i) }.isSuccess) return
        }
        showFeedbackToast("Quản lý tệp")
    }

    private fun openAndroidSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            showFeedbackToast("Không mở được Cài đặt")
        }
    }

    private fun triggerPrintOrShare() {
        val hit = findClickableByLabels(rootInActiveWindow, listOf("print", "in ", "share", "chia sẻ"))
        if (hit != null && hit.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            showFeedbackToast("Đã mở lệnh In (Ctrl+P)")
            return
        }
        runCatching {
            startActivity(Intent(Settings.ACTION_PRINT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        showFeedbackToast("In (Ctrl+P)")
    }

    private fun closeCurrentForegroundApp() {
        val pkg = rootInActiveWindow?.packageName?.toString().orEmpty().lowercase(java.util.Locale.ROOT)
        val isHome = pkg.contains("launcher") || pkg.contains("launchpad") || pkg.contains("miui.home")
        if (isHome) {
            showFeedbackToast("Đang ở màn hình chính")
            return
        }
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        mainHandler.postDelayed({
            val (w, h) = screenSize()
            val px = w * 0.50f
            val path = Path().apply {
                moveTo(px, h * 0.58f)
                lineTo(px, h * 0.08f)
            }
            dispatchOneShotPath(path, 130L)
            mainHandler.postDelayed({
                recentsModeActive = false
                performGlobalAction(GLOBAL_ACTION_HOME)
                showFeedbackToast("Đã đóng ứng dụng hiện tại (Alt+F4)")
            }, 260L)
        }, 320L)
    }

    fun showFeedbackToast(msg: String) {
        mainHandler.post {
            runCatching { Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show() }
        }
    }

    private data class DpadCandidate(val node: AccessibilityNodeInfo, val rect: Rect)

    private fun collectInteractiveNodes(): List<DpadCandidate> {
        val (w, h) = screenSize()
        val sw = w.toInt().coerceAtLeast(1)
        val sh = h.toInt().coerceAtLeast(1)
        val out = mutableListOf<DpadCandidate>()
        val seenRects = HashSet<String>()

        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16) return
            if (node.isVisibleToUser && node.isEnabled) {
                val r = Rect()
                node.getBoundsInScreen(r)
                val valid = r.width() in 8 until (sw * 0.94f).toInt() &&
                    r.height() in 8 until (sh * 0.94f).toInt() &&
                    r.right > 0 && r.bottom > 0 && r.left < sw && r.top < sh
                if (valid && (node.isClickable || node.isFocusable || node.isEditable || node.isCheckable)) {
                    val key = "${r.left},${r.top},${r.right},${r.bottom}"
                    if (seenRects.add(key)) {
                        out.add(DpadCandidate(node, r))
                    }
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1)
            }
        }

        val roots = mutableListOf<AccessibilityNodeInfo>()
        runCatching { windows.forEach { win -> win.root?.let { roots.add(it) } } }
        rootInActiveWindow?.let { if (roots.none { r -> r == it }) roots.add(it) }
        roots.forEach { walk(it, 0) }
        return out
    }

    private fun scoreDpadCandidate(src: Rect, dst: Rect, dir: Int): Long? {
        val majorDist: Int
        val minorDist: Int
        when (dir) {
            View.FOCUS_LEFT -> {
                if (dst.centerX() >= src.centerX() - 2) return null
                majorDist = (src.centerX() - dst.centerX()).coerceAtLeast(1)
                minorDist = abs(src.centerY() - dst.centerY())
            }
            View.FOCUS_RIGHT -> {
                if (dst.centerX() <= src.centerX() + 2) return null
                majorDist = (dst.centerX() - src.centerX()).coerceAtLeast(1)
                minorDist = abs(src.centerY() - dst.centerY())
            }
            View.FOCUS_UP -> {
                if (dst.centerY() >= src.centerY() - 2) return null
                majorDist = (src.centerY() - dst.centerY()).coerceAtLeast(1)
                minorDist = abs(src.centerX() - dst.centerX())
            }
            View.FOCUS_DOWN -> {
                if (dst.centerY() <= src.centerY() + 2) return null
                majorDist = (dst.centerY() - src.centerY()).coerceAtLeast(1)
                minorDist = abs(src.centerX() - dst.centerX())
            }
            else -> return null
        }
        return 13L * majorDist * majorDist + minorDist.toLong() * minorDist
    }

    private fun performDpadMove(focusDir: Int, keyCode: Int, scrollDx: Float, scrollDy: Float) {
        if (suppressOverlayWhileAppForeground && onForwardForegroundDpad?.invoke(keyCode) == true) {
            return
        }
        val cur = findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (cur != null) {
            val next = cur.focusSearch(focusDir)
            if (next != null && next != cur) {
                val r = Rect()
                next.getBoundsInScreen(r)
                if (r.width() > 4 && r.height() > 4) {
                    next.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    next.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                    showDpadFocusHighlight(r)
                    return
                }
            }
        }

        val candidates = collectInteractiveNodes()
        if (candidates.isNotEmpty()) {
            val (w, h) = screenSize()
            val curRect = dpadFocusRect ?: run {
                val nr = Rect()
                if (cur != null) {
                    cur.getBoundsInScreen(nr)
                    if (nr.width() > 0 && nr.height() > 0 && nr.width() < (w * 0.92f).toInt()) nr else null
                } else null
            } ?: run {
                val cx = (lastCursorNx.coerceIn(0f, 1f) * w).toInt()
                val cy = (lastCursorNy.coerceIn(0f, 1f) * h).toInt()
                Rect(cx - 2, cy - 2, cx + 2, cy + 2)
            }

            var best: DpadCandidate? = null
            var bestScore = Long.MAX_VALUE
            for (c in candidates) {
                if (c.rect == curRect) continue
                val sc = scoreDpadCandidate(curRect, c.rect, focusDir) ?: continue
                if (sc < bestScore) {
                    bestScore = sc
                    best = c
                }
            }
            if (best != null) {
                best.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                best.node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                showDpadFocusHighlight(best.rect)
                return
            }
            if (dpadFocusRect == null) {
                val first = candidates.first()
                first.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                first.node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
                showDpadFocusHighlight(first.rect)
                return
            }
        }
        handleScroll(scrollDx, scrollDy, lastCursorNx, lastCursorNy, allowMapZoom = false)
    }

    private fun handleDpadCenterAction() {
        if (suppressOverlayWhileAppForeground && onForwardForegroundDpad?.invoke(KeyEvent.KEYCODE_DPAD_CENTER) == true) {
            return
        }
        val inputFocused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (inputFocused != null && inputFocused.isEditable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                inputFocused.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            ) {
                return
            }
            val submit = findClickableByLabels(rootInActiveWindow, listOf("search", "tìm", "send", "gửi", "go", "done", "xong", "ok"))
            if (submit != null && submit.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        }

        val activeRect = dpadFocusRect
        if (activeRect != null) {
            val matched = collectInteractiveNodes().firstOrNull { it.rect == activeRect }
            var clickNode = matched?.node
            while (clickNode != null && !clickNode.isClickable) {
                clickNode = clickNode.parent
            }
            if (clickNode != null && clickNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return
            }
            val (w, h) = screenSize()
            val px = activeRect.centerX().toFloat().coerceIn(2f, (w - 3f).coerceAtLeast(2f))
            val py = activeRect.centerY().toFloat().coerceIn(2f, (h - 3f).coerceAtLeast(2f))
            val path = Path().apply {
                moveTo(px, py)
                lineTo((px + 1f).coerceAtMost(w - 2f), (py + 1f).coerceAtMost(h - 2f))
            }
            dispatchOneShotPath(path, 55L)
            return
        }

        val a11yFocused = findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        var target = a11yFocused ?: inputFocused
        while (target != null && !target.isClickable) {
            target = target.parent
        }
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return
        }
        val (w, h) = screenSize()
        val px = (lastCursorNx.coerceIn(0f, 1f) * (w - 1f)).coerceIn(2f, (w - 3f).coerceAtLeast(2f))
        val py = (lastCursorNy.coerceIn(0f, 1f) * (h - 1f)).coerceIn(2f, (h - 3f).coerceAtLeast(2f))
        val path = Path().apply {
            moveTo(px, py)
            lineTo((px + 1f).coerceAtMost(w - 2f), (py + 1f).coerceAtMost(h - 2f))
        }
        dispatchOneShotPath(path, 55L)
    }

    fun dispatchAndroidKeyCode(keyCode: Int) {
        mainHandler.post {
            when (keyCode) {
                KeyEvent.KEYCODE_BACK -> performGlobalAction(GLOBAL_ACTION_BACK)
                KeyEvent.KEYCODE_HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
                KeyEvent.KEYCODE_APP_SWITCH -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                KeyEvent.KEYCODE_NOTIFICATION -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
                KeyEvent.KEYCODE_POWER -> performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)
                KeyEvent.KEYCODE_DPAD_UP -> performDpadMove(View.FOCUS_UP, KeyEvent.KEYCODE_DPAD_UP, 0f, 1f)
                KeyEvent.KEYCODE_DPAD_DOWN -> performDpadMove(View.FOCUS_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, 0f, -1f)
                KeyEvent.KEYCODE_DPAD_LEFT -> performDpadMove(View.FOCUS_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, 1f, 0f)
                KeyEvent.KEYCODE_DPAD_RIGHT -> performDpadMove(View.FOCUS_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, -1f, 0f)
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> handleDpadCenterAction()
                KeyEvent.KEYCODE_VOLUME_UP -> handleSpecialKey("VolumeUp")
                KeyEvent.KEYCODE_VOLUME_DOWN -> handleSpecialKey("VolumeDown")
                KeyEvent.KEYCODE_VOLUME_MUTE -> handleSpecialKey("VolumeMute")
                KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST -> launchVoiceAssistant()
                else -> {
                    if (keyCode in MEDIA_SESSION_KEYCODES) {
                        dispatchMediaKey(keyCode)
                    } else if (!(suppressOverlayWhileAppForeground && onForwardForegroundDpad?.invoke(keyCode) == true)) {
                        showFeedbackToast("Đã chạy phím ${KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")}")
                    }
                }
            }
        }
    }

    private fun dispatchMediaKey(keyCode: Int) {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now + 15L, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun launchVoiceAssistant() {
        val primary = Intent(Intent.ACTION_VOICE_COMMAND).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(primary) }.isSuccess) return
        val search = Intent(RecognizerIntent.ACTION_WEB_SEARCH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { startActivity(search) }.isSuccess) return
        dispatchMediaKey(KeyEvent.KEYCODE_VOICE_ASSIST)
        showFeedbackToast("Trợ lý giọng nói")
    }

    private fun toggleMicMute() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val curMuted = micMutedState ?: am.isMicrophoneMute
        val nextMute = !curMuted
        micMutedState = nextMute
        runCatching { am.isMicrophoneMute = nextMute }
        runCatching { am.setParameters("mic_mute=${if (nextMute) "true" else "false"}") }
        if (am.isMicrophoneMute != nextMute) {
            runCatching {
                dispatchMediaKey(KeyEvent.KEYCODE_MUTE)
                mainHandler.postDelayed({
                    runCatching { am.isMicrophoneMute = nextMute }
                }, 40L)
            }
        }
        showFeedbackToast(if (nextMute) "Mic: Đã tắt" else "Mic: Đã bật")
    }

    private fun adjustScreenBrightness(delta: Int) {
        if (Settings.System.canWrite(this)) {
            runCatching {
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                val cur = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                val next = (cur + delta).coerceIn(15, 255)
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, next)
                val pct = ((next / 255f) * 100f).toInt().coerceIn(5, 100)
                showFeedbackToast("Độ sáng: $pct%")
                return
            }
        } else {
            showFeedbackToast("Cần bật quyền 'Sửa cài đặt hệ thống' cho DUO")
        }
        onAdjustBrightnessFallback?.invoke(delta)
    }

    private fun toggleAutoRotate() {
        if (Settings.System.canWrite(this)) {
            runCatching {
                val cur = Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0)
                val next = if (cur == 0) 1 else 0
                Settings.System.putInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, next)
                showFeedbackToast(if (next == 1) "Xoay màn hình: Tự động" else "Xoay màn hình: Đã khóa")
                return
            }
        } else {
            showFeedbackToast("Cần bật quyền 'Sửa cài đặt hệ thống' cho DUO")
        }
        onToggleAutoRotateFallback?.invoke()
    }

    private fun takeSystemScreenshot() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val ok = performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
            if (ok) {
                showFeedbackToast("Đã chụp ảnh màn hình")
                return
            }
        }
        showFeedbackToast("Thiết bị không hỗ trợ chụp ảnh qua Accessibility")
    }

    private fun findBestNodeAt(px: Float, py: Float, requireClickable: Boolean): AccessibilityNodeInfo? {
        val ix = px.toInt()
        val iy = py.toInt()
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        val rect = Rect()

        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null) return
            node.getBoundsInScreen(rect)
            val hasBounds = rect.width() > 0 && rect.height() > 0
            val contains = hasBounds && rect.contains(ix, iy)
            if (contains) {
                val matches = if (requireClickable) {
                    node.isClickable || node.isCheckable || node.actionList.any {
                        it.id == AccessibilityNodeInfo.ACTION_CLICK
                    }
                } else {
                    node.isFocusable || node.isClickable || node.isCheckable
                }
                if (matches && node.isVisibleToUser && node.isEnabled) {
                    val area = rect.width().toLong() * rect.height().toLong()
                    if (area in 1 until bestArea) {
                        bestArea = area
                        best = node
                    }
                }
            }
            // Only prune subtrees that have valid non-zero bounds outside (ix, iy)
            if (hasBounds && !contains) return
            for (i in 0 until node.childCount) {
                scan(node.getChild(i))
            }
        }

        val winList = runCatching { windows }.getOrNull()
        if (!winList.isNullOrEmpty()) {
            val sorted = winList.sortedByDescending { it.layer }
            for (win in sorted) {
                if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                val root = win.root ?: continue
                scan(root)
                if (best != null) return best
            }
        }
        runCatching { scan(rootInActiveWindow) }
        return best
    }

    private fun performNodeScrollAt(px: Float, py: Float, dx: Float, dy: Float): Boolean {
        val ix = px.toInt()
        val iy = py.toInt()
        val rect = Rect()
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE

        fun scan(node: AccessibilityNodeInfo?) {
            if (node == null) return
            node.getBoundsInScreen(rect)
            val hasBounds = rect.width() > 0 && rect.height() > 0
            if (hasBounds && !rect.contains(ix, iy)) return
            val canFwd = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
            val canBwd = node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD }
            if ((node.isScrollable || canFwd || canBwd) && node.isVisibleToUser && hasBounds) {
                val area = rect.width().toLong() * rect.height().toLong()
                if (area in 1 until bestArea) {
                    bestArea = area
                    best = node
                }
            }
            for (i in 0 until node.childCount) scan(node.getChild(i))
        }

        val winList = runCatching { windows }.getOrNull()
        if (!winList.isNullOrEmpty()) {
            for (win in winList.sortedByDescending { it.layer }) {
                if (win.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
                win.root?.let { scan(it) }
                if (best != null) break
            }
        }
        if (best == null) runCatching { scan(rootInActiveWindow) }
        val target = best ?: return false
        val primaryDelta = if (abs(dy) >= abs(dx)) dy else dx
        val action = if (primaryDelta < 0f) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val ok = runCatching { target.performAction(action) }.getOrDefault(false)
        Log.i(TAG, "Node scroll at ($ix,$iy) dx=$dx dy=$dy action=$action ok=$ok")
        return ok
    }

    private fun focusNodeAt(px: Float, py: Float) {
        val node = findBestNodeAt(px, py, requireClickable = false) ?: return
        runCatching {
            if (node.isFocusable) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
        }
    }

    private fun performNodeClickAt(px: Float, py: Float): Boolean {
        val raw = findBestNodeAt(px, py, requireClickable = true)
            ?: findBestNodeAt(px, py, requireClickable = false)
            ?: return false
        // Walk up up to 4 ancestors if leaf node doesn't accept ACTION_CLICK itself (common on Android TV Leanback cards!)
        var cur: AccessibilityNodeInfo? = raw
        var depth = 0
        while (cur != null && depth <= 4) {
            val clicked = runCatching {
                if (cur.isFocusable) cur.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }.getOrDefault(false)
            if (clicked) {
                Log.i(TAG, "Node click succeeded at (${px.toInt()},${py.toInt()}) depth=$depth pkg=${cur.packageName}")
                return true
            }
            cur = runCatching { cur.parent }.getOrNull()
            depth++
        }
        Log.w(TAG, "Node click returned false at (${px.toInt()},${py.toInt()})")
        return false
    }

    private val screenshotExecutor by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }

    /**
     * Captures the live display bitmap via Android 11+ AccessibilityService.takeScreenshot()
     * WITHOUT using MediaProjection (zero conflict with USB DAC Bridge / AudioPlaybackCapture apps!).
     * Isolated in Api30AccessibilityScreenshot so Android 9/10 ART never hits NoClassDefFoundError.
     */
    fun captureDisplayBitmap(onResult: (android.graphics.Bitmap?, Int) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onResult(null, -1)
            return
        }
        Api30AccessibilityScreenshot.capture(this, screenshotExecutor, onResult)
    }

    private fun dispatchOneShotPath(
        path: Path,
        durationMs: Long,
        fallbackClickX: Float? = null,
        fallbackClickY: Float? = null
    ) {
        val ok = runCatching {
            val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceAtLeast(20L))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        Log.d(TAG, "One-shot gesture completed")
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        Log.w(TAG, "One-shot gesture cancelled")
                        if (fallbackClickX != null && fallbackClickY != null) {
                            performNodeClickAt(fallbackClickX, fallbackClickY)
                        }
                    }
                },
                mainHandler
            )
        }.getOrDefault(false)
        if (!ok) {
            Log.w(TAG, "dispatchOneShotPath returned false")
            if (fallbackClickX != null && fallbackClickY != null) {
                performNodeClickAt(fallbackClickX, fallbackClickY)
            }
        }
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
private object Api30AccessibilityScreenshot {
    fun capture(
        service: AccessibilityService,
        executor: java.util.concurrent.Executor,
        onResult: (android.graphics.Bitmap?, Int) -> Unit
    ) {
        runCatching {
            service.takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                executor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val hb = screenshot.hardwareBuffer
                        val copy = try {
                            val hw = android.graphics.Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            val sw = hw?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            hw?.recycle()
                            sw
                        } catch (_: Throwable) {
                            null
                        } finally {
                            runCatching { hb.close() }
                        }
                        onResult(copy, 0)
                    }

                    override fun onFailure(errorCode: Int) {
                        onResult(null, errorCode)
                    }
                }
            )
        }.onFailure {
            onResult(null, -2)
        }
    }
}
