package com.duo.remote

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent as AndroidKeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Monitor
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.duo.remote.control.DuoAccessibilityService
import com.duo.remote.core.AppUpdateInfo
import com.duo.remote.core.AppUpdater
import com.duo.remote.core.DUO_LANG_OPTIONS
import com.duo.remote.core.DiscoveredHost
import com.duo.remote.core.DuoBackgroundService
import com.duo.remote.core.DuoClient
import com.duo.remote.core.DuoClientHolder
import com.duo.remote.core.DuoLogExporter
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoPreferencesStore
import com.duo.remote.core.DuoProtocol
import com.duo.remote.core.PendingAndroidStreamReq
import com.duo.remote.media.DuoCaptureService
import com.duo.remote.network.NetworkSpeedDialog
import com.duo.remote.network.NetworkSpeedMonitor
import com.duo.remote.network.NetworkSpeedSnapshot
import com.duo.remote.network.speedColorForScore
import com.duo.remote.ui.AuthScreen
import com.duo.remote.ui.DisplayScreen
import com.duo.remote.ui.DuoAdvancedBottomBar
import com.duo.remote.ui.DuoAdvancedTopBar
import com.duo.remote.ui.DuoAppModalsHost
import com.duo.remote.ui.DuoColors
import com.duo.remote.ui.DuoConnectTabHost
import com.duo.remote.ui.DuoFilesTabHost
import com.duo.remote.ui.DuoHostUiActions
import com.duo.remote.ui.DuoMinimalBottomBar
import com.duo.remote.ui.DuoMinimalTopBar
import com.duo.remote.ui.DuoMusicTabHost
import com.duo.remote.ui.DuoStatusBanners
import com.duo.remote.ui.DuoTheme
import com.duo.remote.ui.EmbeddedRdpScreen
import com.duo.remote.ui.PermissionGateScreen
import com.duo.remote.ui.duoInteractive
import com.duo.remote.ui.inspectMandatoryPermissions
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var client: DuoClient
    private var pendingProjectionCallback: (() -> Unit)? = null
    private var pendingFilePickAction: ((List<Uri>) -> Unit)? = null
    private var pendingFolderPickAction: ((Uri) -> Unit)? = null
    private var currentRotationIndex = 0 // 0, 1, 2, 3
    private var screenOffModeState = mutableStateOf(false)
    private var screenDimmedForSecondOnly = false

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val cb = pendingProjectionCallback
            pendingProjectionCallback = null
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                DuoCaptureService.pendingResultCode = result.resultCode
                DuoCaptureService.pendingResultData = result.data
                DuoCaptureService.onReadyCallback = { cb?.invoke() }
                val svcIntent = Intent(this, DuoCaptureService::class.java)
                ContextCompat.startForegroundService(this, svcIntent)
            } else {
                // Even if MediaProjection was dismissed/canceled (e.g. headless Android TV or OEM restriction),
                // notify callback so DuoClient can seamlessly fall back to zero-conflict Accessibility H.264!
                cb?.invoke()
            }
        }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val act = pendingFilePickAction
            pendingFilePickAction = null
            if (!uris.isNullOrEmpty()) {
                if (act != null) act(uris) else client.uploadFilesToWindows(uris)
            }
        }

    private val folderPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val act = pendingFolderPickAction
            pendingFolderPickAction = null
            if (uri != null) {
                if (act != null) {
                    act(uri)
                } else {
                    val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    runCatching { contentResolver.takePersistableUriPermission(uri, flags) }
                    val seg = uri.lastPathSegment?.substringAfter(':', uri.lastPathSegment ?: "")?.trim().orEmpty()
                    val label = seg.ifBlank { "Thư mục đã chọn" }
                    client.setCustomDownloadLocation(uri, label)
                }
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            client.refreshAndroidMusic()
            client.refreshNetTelemetry()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashBreadcrumbHandler()
        hideSystemStatusBars()
        // Never allow Android TV (MiTV-AFKR0) or EMUI/HarmonyOS (MNA-AL00) to sleep while DUO is open
        // unless the user explicitly enables Screen-Off Audio Mode!
        applyWindowKeepAwakeState()
        // Keep CPU & Wi-Fi awake via foreground service while DUO is open (continues running even when screen turns off).
        DuoBackgroundService.syncState(
            applicationContext,
            true,
            "DUO đang chạy nền (Chống tự ngủ · hoạt động khi tắt màn hình)"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { window.decorView.isForceDarkAllowed = false }
        }

        client = DuoClientHolder.get(applicationContext).apply {
            onRequestMediaProjection = { onGranted ->
                runOnUiThread {
                    pendingProjectionCallback = onGranted
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    projectionLauncher.launch(mpm.createScreenCaptureIntent())
                }
            }
            onRotateScreenRequested = { rotation ->
                runOnUiThread { applyScreenRotation(rotation) }
            }
            onOpenAccessibilityRequested = {
                Thread({
                    val enabled = DuoAccessibilityService.enableDirectlyViaSecureSettings(
                        applicationContext,
                        forceCycleIfStuck = true
                    )
                    if (!enabled) {
                        runOnUiThread {
                            runCatching {
                                startActivity(
                                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    }
                }, "duo-a11y-open").start()
            }
            onScreenBlankChanged = { blank ->
                runOnUiThread { applyScreenDimMode(blank) }
            }
            onWakeScreenRequested = {
                runOnUiThread { wakeActivityWindow() }
            }
            onKvmActiveChanged = { kvmOn ->
                runOnUiThread {
                    if (kvmOn) {
                        // Hide DUO smoothly into background while keeping it healthy & visible in Recents
                        // (setExcludeFromRecents(true) caused EMUI/HarmonyOS on MNA-AL00 to freeze/vanish DUO!).
                        setTaskLockedInRecents(false)
                        moveTaskToBack(true)
                    } else {
                        // Host turned off/disconnected KVM -> automatically bring DUO back to foreground!
                        bringDuoToForeground()
                    }
                }
            }
            onExitAppRequested = {
                runOnUiThread {
                    runCatching { DuoBackgroundService.syncState(applicationContext, false, "") }
                    runCatching { finishAndRemoveTask() }
                    runCatching { finishAffinity() }
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }, 180L)
                }
            }
        }
        DuoAccessibilityService.onForwardForegroundDpad = { keyCode ->
            runCatching {
                runOnUiThread {
                    super.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, keyCode))
                    super.dispatchKeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_UP, keyCode))
                }
            }.isSuccess
        }
        DuoAccessibilityService.onAdjustBrightnessFallback = { delta ->
            runOnUiThread { adjustWindowBrightnessFallback(delta) }
        }

        val intentRelay = intent?.getStringExtra("relay")
        val intentDeviceId = intent?.getStringExtra("deviceId")
        val intentHost = intent?.getStringExtra("host")
        val intentUsbAutoConnect = intent?.getStringExtra("usb_auto_connect") == "1" ||
            intent?.getStringExtra("host_locked") == "1"
        val intentUsbPrompt = intent?.getStringExtra("usb_prompt") == "1"
        if (intentUsbAutoConnect) {
            val hIp = intentHost ?: "127.0.0.1"
            val uSerial = intent?.getStringExtra("usb_serial") ?: ""
            client.autoConnectUsbHost(hIp, uSerial)
        } else if (intentUsbPrompt) {
            val hName = intent?.getStringExtra("host_name") ?: "Windows PC"
            val hIp = intentHost ?: "127.0.0.1"
            val uSerial = intent?.getStringExtra("usb_serial") ?: ""
            client.triggerUsbConnectPrompt(hName, hIp, uSerial)
        } else if (!intentRelay.isNullOrBlank() && !intentDeviceId.isNullOrBlank()) {
            client.connectViaRelay(intentRelay, intentDeviceId)
        } else if (!intentHost.isNullOrBlank()) {
            val port = intent.getIntExtra("port", DuoProtocol.HUB_PORT)
            client.connect(intentHost, port)
        }
        if (intent?.getBooleanExtra("wake_screen", false) == true) {
            wakeActivityWindow()
        }
        handleMusicTabIntent(intent)
        client.handleUsbIntent(intent)

        setContent {
            val duoPrefs = remember { getSharedPreferences("duo_prefs", MODE_PRIVATE) }
            var themeModePref by remember {
                mutableStateOf(duoPrefs.getString("theme_mode", "light") ?: "light")
            }
            var uiModePref by remember {
                mutableStateOf(duoPrefs.getString("ui_mode", "minimal") ?: "minimal")
            }
            var autoStartBootPref by remember {
                mutableStateOf(duoPrefs.getBoolean("auto_start_on_boot", true))
            }
            var spatialCardTransparencyPct by remember {
                mutableStateOf(duoPrefs.getInt("spatial_card_transparency_pct", 50).coerceIn(0, 100))
            }
            val syncedThemeMode by client.syncedThemeMode.collectAsState()
            val syncedUiMode by client.syncedUiMode.collectAsState()
            val syncedSpatialOpacity by client.syncedSpatialOpacity.collectAsState()
            LaunchedEffect(syncedThemeMode) {
                val next = syncedThemeMode
                if (next == "dark" || next == "light") {
                    themeModePref = next
                }
            }
            LaunchedEffect(syncedUiMode) {
                val next = syncedUiMode
                if (next == "minimal" || next == "advanced") {
                    uiModePref = next
                }
            }
            LaunchedEffect(syncedSpatialOpacity) {
                val next = syncedSpatialOpacity
                if (next != null) {
                    spatialCardTransparencyPct = next.coerceIn(0, 100)
                }
            }
            val kvmMouseSettings by client.kvmMouseSettings.collectAsState()
            val learningKvmButton by client.learningKvmButton.collectAsState()
            val kvmLearnStatusText by client.kvmLearnStatusText.collectAsState()
            DuoTheme(themeMode = themeModePref) {
                var permissionsGranted by remember {
                    mutableStateOf(inspectMandatoryPermissions(this@MainActivity).allMandatoryGranted)
                }
                if (!permissionsGranted) {
                    PermissionGateScreen(
                        onRequestRuntimePermissions = { requestAppPermissions() },
                        onCompleted = { permissionsGranted = true }
                    )
                } else {
                    val hostActions = DuoHostUiActions(
                        themeModePref = themeModePref,
                        onChangeThemeMode = { mode ->
                            themeModePref = mode
                            duoPrefs.edit().putString("theme_mode", mode).apply()
                            client.pushAccountSettingsFromUi(themeMode = mode)
                        },
                        uiModePref = uiModePref,
                        onChangeUiMode = { mode ->
                            uiModePref = mode
                            duoPrefs.edit().putString("ui_mode", mode).apply()
                            client.pushAccountSettingsFromUi(uiMode = mode)
                        },
                        autoStartBoot = autoStartBootPref,
                        onToggleAutoStartBoot = { enabled ->
                            autoStartBootPref = enabled
                            duoPrefs.edit().putBoolean("auto_start_on_boot", enabled).apply()
                        },
                        spatialCardTransparencyPct = spatialCardTransparencyPct,
                        onChangeSpatialCardTransparency = { pct ->
                            val clean = pct.coerceIn(0, 100)
                            spatialCardTransparencyPct = clean
                            duoPrefs.edit().putInt("spatial_card_transparency_pct", clean).apply()
                            val curSpatial = com.duo.remote.media.SpatialAudioStore.load(this@MainActivity)
                            com.duo.remote.media.SpatialAudioStore.save(
                                this@MainActivity,
                                curSpatial.copy(speakerCardTransparencyPct = clean)
                            )
                            client.pushAccountSettingsFromUi(spatialCardOpacity = clean)
                        },
                        kvmMouseSettings = kvmMouseSettings,
                        onChangeKvmMouseSettings = { cfg -> client.updateKvmMouseSettings(cfg) },
                        onResetKvmMouseSettings = { client.resetKvmMouseSettings() },
                        learningKvmButton = learningKvmButton,
                        kvmLearnStatusText = kvmLearnStatusText,
                        onToggleLearnKvmButton = {
                            if (learningKvmButton) client.stopLearnKvmButton() else client.startLearnKvmButton()
                        },
                        onOpenAccessibility = {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        },
                        onRequestRuntimePermissions = { requestAppPermissions() },
                        onPickFiles = { action ->
                            pendingFilePickAction = action
                            filePickerLauncher.launch(arrayOf("*/*"))
                        },
                        onPickStorageFolder = {
                            pendingFolderPickAction = null
                            folderPickerLauncher.launch(null)
                        },
                        onPickFolderToScanPackages = { onPicked ->
                            pendingFolderPickAction = onPicked
                            folderPickerLauncher.launch(null)
                        },
                        onLaunchPackageInstallerForUris = { uris ->
                            if (uris.isNotEmpty()) {
                                val pkgIntent = Intent(this@MainActivity, PackageInstallerActivity::class.java).apply {
                                    action = Intent.ACTION_SEND_MULTIPLE
                                    type = "*/*"
                                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                startActivity(pkgIntent)
                            }
                        },
                        onRunInBackground = {
                            setTaskLockedInRecents(false)
                            moveTaskToBack(true)
                        },
                        screenOffMode = screenOffModeState.value,
                        onToggleScreenOffMode = { enable ->
                            screenOffModeState.value = enable
                            applyWindowKeepAwakeState()
                        },
                        onSetRecentsLock = { _ ->
                            // Never exclude DUO from Recents on Android 12+ / Huawei EMUI (causes process freeze/vanish).
                            setTaskLockedInRecents(false)
                        }
                    )
                    DuoAndroidApp(client = client, hostActions = hostActions)
                }
            }
        }
    }

    private fun bringDuoToForeground() {
        runCatching {
            val intent = Intent(applicationContext, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            applicationContext.startActivity(intent)
        }.onFailure {
            // Fallback for Android 12+ background activity start restriction
            runCatching { com.duo.remote.core.DuoBackgroundService.triggerWakeScreenNotification(applicationContext) }
        }
    }

    private fun setTaskLockedInRecents(locked: Boolean) {
        runCatching {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            am.appTasks.forEach { task ->
                task.setExcludeFromRecents(locked)
            }
        }
    }

    private fun applyScreenRotation(rotation: String) {
        currentRotationIndex = if (rotation == "next") {
            (currentRotationIndex + 1) % 4
        } else {
            ((rotation.toIntOrNull() ?: 0) % 4 + 4) % 4
        }

        // System-wide rotation (works identically for BOTH natural-portrait phones & natural-landscape hubs/tablets!)
        if (Settings.System.canWrite(this)) {
            runCatching {
                Settings.System.putInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0)
                Settings.System.putInt(contentResolver, Settings.System.USER_ROTATION, currentRotationIndex)
            }
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            // Fallback in-app rotation respecting device natural orientation
            val dm = resources.displayMetrics
            @Suppress("DEPRECATION")
            val curSurfaceRot = windowManager.defaultDisplay.rotation
            val isCurrentlyLand = dm.widthPixels > dm.heightPixels
            val naturalLandscape = if (curSurfaceRot == android.view.Surface.ROTATION_0 || curSurfaceRot == android.view.Surface.ROTATION_180) {
                isCurrentlyLand
            } else {
                !isCurrentlyLand
            }
            requestedOrientation = if (naturalLandscape) {
                when (currentRotationIndex) {
                    1 -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    2 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                    3 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
                    else -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
            } else {
                when (currentRotationIndex) {
                    1 -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                    2 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
                    3 -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
                    else -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }
        }
        client.notifyOrientationChanged(currentRotationIndex)
    }

    private fun applyWindowKeepAwakeState() {
        val lp = window.attributes
        val userOff = screenOffModeState.value
        if (userOff) {
            // Allow physical screen timeout / sleep while DuoBackgroundService keeps audio running in background
            lp.screenBrightness = 0.01f
            window.attributes = lp
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            runCatching { window.decorView.keepScreenOn = false }
        } else {
            // Keep screen permanently awake on MiTV-AFKR0 (prevents TV screensaver) & MNA-AL00 while DUO is open
            lp.screenBrightness = if (screenDimmedForSecondOnly) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            runCatching { window.decorView.keepScreenOn = true }
        }
    }

    private fun applyScreenDimMode(blank: Boolean) {
        screenDimmedForSecondOnly = blank
        applyWindowKeepAwakeState()
    }

    @Suppress("DEPRECATION")
    private fun wakeActivityWindow() {
        applyScreenDimMode(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching {
                    val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                    km?.requestDismissKeyguard(this, null)
                }
            }
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    internal var requestedTabState = mutableIntStateOf(-1)
    internal var requestedTabEpoch = mutableIntStateOf(0)

    private fun handleMusicTabIntent(inIntent: Intent?) {
        if (inIntent == null) return
        val openTab = inIntent.getStringExtra("open_tab")
        if (openTab == "music" ||
            inIntent.action == "android.media.action.MEDIA_PLAY_FROM_SEARCH" ||
            inIntent.categories?.contains(Intent.CATEGORY_APP_MUSIC) == true
        ) {
            requestedTabState.intValue = 3
            requestedTabEpoch.intValue = requestedTabEpoch.intValue + 1
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleMusicTabIntent(intent)
        if (::client.isInitialized) {
            client.handleUsbIntent(intent)
        }
        if (intent.getBooleanExtra("wake_screen", false)) {
            wakeActivityWindow()
        }
        val intentRelay = intent.getStringExtra("relay")
        val intentDeviceId = intent.getStringExtra("deviceId")
        val intentHost = intent.getStringExtra("host")
        val intentUsbAutoConnect = intent.getStringExtra("usb_auto_connect") == "1" ||
            intent.getStringExtra("host_locked") == "1"
        val intentUsbPrompt = intent.getStringExtra("usb_prompt") == "1"
        if (intentUsbAutoConnect) {
            val hIp = intentHost ?: "127.0.0.1"
            val uSerial = intent.getStringExtra("usb_serial") ?: ""
            client.autoConnectUsbHost(hIp, uSerial)
        } else if (intentUsbPrompt) {
            val hName = intent.getStringExtra("host_name") ?: "Windows PC"
            val hIp = intentHost ?: "127.0.0.1"
            val uSerial = intent.getStringExtra("usb_serial") ?: ""
            client.triggerUsbConnectPrompt(hName, hIp, uSerial)
        } else if (!intentRelay.isNullOrBlank() && !intentDeviceId.isNullOrBlank()) {
            client.connectViaRelay(intentRelay, intentDeviceId)
        } else if (!intentHost.isNullOrBlank()) {
            val port = intent.getIntExtra("port", DuoProtocol.HUB_PORT)
            client.connect(intentHost, port)
        }
        if (intent?.getBooleanExtra("wake_screen", false) == true) {
            wakeActivityWindow()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        client.notifyOrientationChanged(currentRotationIndex)
    }

    private fun requestAppPermissions() {
        val perms = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.ACCESS_FINE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.READ_MEDIA_AUDIO)
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    override fun onResume() {
        super.onResume()
        DuoAccessibilityService.restoreAfterUpgradeIfNeeded(applicationContext, fromUpgradeOrBoot = false)
        hideSystemStatusBars()
        applyWindowKeepAwakeState()
        client.setForegroundState(true)
        client.refreshExternalNetworkNow()
        client.syncHostClipboardNow(force = false)
    }

    override fun onPause() {
        super.onPause()
        client.setForegroundState(false)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemStatusBars()
            if (::client.isInitialized) client.refreshExternalNetworkNow()
        }
    }

    private fun installCrashBreadcrumbHandler() {
        runCatching {
            val crashFile = java.io.File(applicationContext.filesDir, "duo_last_crash.log")
            if (crashFile.exists()) {
                val prev = crashFile.readText().trim()
                if (prev.isNotBlank()) {
                    DuoLogger.error("crash", "Previous crash detected:\n${prev.take(1600)}")
                }
                crashFile.delete()
            }
            val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
            if (prevHandler?.javaClass?.name?.startsWith("com.duo.remote.") != true) {
                Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                    runCatching {
                        val sw = java.io.StringWriter()
                        throwable.printStackTrace(java.io.PrintWriter(sw))
                        crashFile.writeText("Thread=${thread.name} Ver=${AppUpdater.CURRENT_VERSION}\n$sw")
                    }
                    prevHandler?.uncaughtException(thread, throwable)
                }
            }
        }
    }

    private fun hideSystemStatusBars() {
        runCatching {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
            WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.statusBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    private fun adjustWindowBrightnessFallback(delta: Int) {
        val lp = window.attributes
        val cur = if (lp.screenBrightness in 0f..1f) lp.screenBrightness else 0.55f
        val next = (cur + delta / 255f).coerceIn(0.08f, 1.0f)
        lp.screenBrightness = next
        window.attributes = lp
        DuoAccessibilityService.instance?.showFeedbackToast("Độ sáng cửa sổ: ${(next * 100).toInt()}%")
    }

    override fun dispatchGenericMotionEvent(event: android.view.MotionEvent?): Boolean {
        if (event != null && ::client.isInitialized && client.learningKvmButton.value) {
            if (event.actionMasked == android.view.MotionEvent.ACTION_BUTTON_PRESS) {
                val btn = event.actionButton
                val mapped = when (btn) {
                    android.view.MotionEvent.BUTTON_TERTIARY -> "mouse:middle" to "Nút giữa (Nhấn con lăn)"
                    android.view.MotionEvent.BUTTON_BACK -> "mouse:xbutton1" to "Nút phụ 1 (Back / Hông trái)"
                    android.view.MotionEvent.BUTTON_FORWARD -> "mouse:xbutton2" to "Nút phụ 2 (Forward / Hông phải)"
                    android.view.MotionEvent.BUTTON_STYLUS_PRIMARY -> "mouse:xbutton3" to "Nút chuột phụ #3 (Stylus 1)"
                    android.view.MotionEvent.BUTTON_STYLUS_SECONDARY -> "mouse:xbutton4" to "Nút chuột phụ #4 (Stylus 2)"
                    else -> null
                }
                if (mapped != null && client.consumeLearningKvmButton(mapped.first, mapped.second)) {
                    return true
                }
            }
            if (event.actionMasked == android.view.MotionEvent.ACTION_SCROLL) {
                val h = event.getAxisValue(android.view.MotionEvent.AXIS_HSCROLL)
                if (kotlin.math.abs(h) > 0.1f) {
                    val mapped = if (h < 0f) {
                        "mouse:tilt_left" to "Gạt con lăn trái (Tilt Left)"
                    } else {
                        "mouse:tilt_right" to "Gạt con lăn phải (Tilt Right)"
                    }
                    if (client.consumeLearningKvmButton(mapped.first, mapped.second)) {
                        return true
                    }
                }
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: AndroidKeyEvent): Boolean {
        if (event.action == AndroidKeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (::client.isInitialized) {
                if (client.learningKvmButton.value) {
                    val kc = event.keyCode
                    if (kc == AndroidKeyEvent.KEYCODE_ESCAPE) {
                        client.stopLearnKvmButton()
                        return true
                    }
                    val mapped = when (kc) {
                        AndroidKeyEvent.KEYCODE_BACK -> "mouse:xbutton1" to "Nút phụ 1 (Back / Hông trái)"
                        AndroidKeyEvent.KEYCODE_FORWARD -> "mouse:xbutton2" to "Nút phụ 2 (Forward / Hông phải)"
                        else -> "key:$kc" to "Phím ngoại vi (${AndroidKeyEvent.keyCodeToString(kc).removePrefix("KEYCODE_")})"
                    }
                    if (client.consumeLearningKvmButton(mapped.first, mapped.second)) {
                        return true
                    }
                }
                if (client.consumeLearningDpadKey(event.keyCode)) {
                    return true
                }
            }
        }
        if (::client.isInitialized && com.duo.remote.ui.WindowsKeyMapper.isPhysicalKeyboardEvent(event)) {
            if (client.activeHardwareKeyHandler?.invoke(event) == true) {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        super.onDestroy()
        client.setForegroundState(false)
        // Do NOT call client.release() here — DuoClientHolder + DuoBackgroundService keep
        // KVM, Background File Transfers & Music Streaming alive seamlessly when switching apps!
    }
}

@Composable
private fun DuoAndroidApp(
    client: DuoClient,
    hostActions: DuoHostUiActions
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var tabFocusEpoch by remember { mutableIntStateOf(0) }
    val connectEntryFocus = remember { FocusRequester() }
    val filesEntryFocus = remember { FocusRequester() }
    LaunchedEffect(tab) {
        if (tab !in 0..3) tab = 0
    }
    LaunchedEffect(tab, tabFocusEpoch) {
        if (tabFocusEpoch > 0) {
            kotlinx.coroutines.delay(60L)
            when (tab) {
                0 -> runCatching { connectEntryFocus.requestFocus() }
                2 -> runCatching { filesEntryFocus.requestFocus() }
            }
        }
    }
    var isDisplayFullscreen by rememberSaveable { mutableStateOf(false) }
    val hostActForTab = LocalContext.current as? MainActivity
    val reqTabEpoch = hostActForTab?.requestedTabEpoch?.intValue ?: 0
    val reqTabTarget = hostActForTab?.requestedTabState?.intValue ?: -1
    LaunchedEffect(reqTabEpoch) {
        if (reqTabEpoch > 0 && reqTabTarget in 0..3) {
            tab = reqTabTarget
            isDisplayFullscreen = false
        }
    }

    val state by client.state.collectAsState()
    var speedSnapshot by remember { mutableStateOf(NetworkSpeedSnapshot(ratingLabel = "Đang đo...", testing = true)) }
    val embeddedRdpState by client.embeddedRdpState.collectAsState()
    if (embeddedRdpState.active) {
        val inputAssistEnabled by client.prefsStore.inputAssistEnabled.collectAsState()
        EmbeddedRdpScreen(
            session = client.embeddedRdpSession,
            networkSpeedMbps = speedSnapshot.downloadMbps,
            inputAssistEnabled = inputAssistEnabled,
            onToggleInputAssist = { client.prefsStore.setInputAssistEnabled(!inputAssistEnabled) },
            onRegisterHardwareKeyHandler = { handler -> client.activeHardwareKeyHandler = handler },
            onSwitchToDuo = {
                client.switchControlProtocol("duo") {
                    tab = 1
                    isDisplayFullscreen = true
                }
            },
            onClose = { client.disconnectEmbeddedRdp() }
        )
        return
    }
    val authSession by client.authManager.session.collectAsState()
    val savedRelayUrl by client.authManager.savedRelayUrl.collectAsState()
    val discovered by client.discovery.hosts.collectAsState()
    val logEntries by DuoLogger.entries.collectAsState()
    val installerStatusBanner by client.installerStatusBanner.collectAsState()
    val installerSendState by client.installerSendState.collectAsState()
    val hostClients by client.hostClients.collectAsState()

    LaunchedEffect(installerSendState.active, installerSendState.percent, installerSendState.completed) {
        if (!installerSendState.active && (installerSendState.completed || installerSendState.percent >= 100)) {
            kotlinx.coroutines.delay(1300L)
            client.resetInstallerSendProgress()
        }
    }
    val a11yCheckCtx = LocalContext.current.applicationContext
    val accessibilityServiceBound by DuoAccessibilityService.isServiceEnabled.collectAsState()
    val accessibilityInSettings by DuoAccessibilityService.isEnabledInSettings.collectAsState()
    val lifecycleOwnerForA11y = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwnerForA11y) {
        DuoAccessibilityService.startSettingsObserver(a11yCheckCtx)
        val obs = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                DuoAccessibilityService.refreshSettingsEnabledState(a11yCheckCtx)
                DuoAccessibilityService.attemptSelfHealRebind(a11yCheckCtx)
            }
        }
        lifecycleOwnerForA11y.lifecycle.addObserver(obs)
        onDispose { lifecycleOwnerForA11y.lifecycle.removeObserver(obs) }
    }
    val accessibilityEnabled = accessibilityServiceBound || accessibilityInSettings
    val langPref by client.prefsStore.langPref.collectAsState()
    val onboardingDone by client.prefsStore.onboardingDone.collectAsState()
    val strings = remember(langPref) { DuoPreferencesStore.stringsFor(langPref) }
    val effectiveLangCode = remember(langPref) { DuoPreferencesStore.resolveEffectiveCode(langPref).uppercase() }

    var showLangDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showSendInstallerDialog by remember { mutableStateOf(false) }
    var showMinimalAccountDialog by remember { mutableStateOf(false) }
    var logoSpeedVisible by remember { mutableStateOf(false) }
    var logoSpeedTesting by remember { mutableStateOf(false) }
    var logoSpeedJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val logoSpeedScope = rememberCoroutineScope()
    val isMinimalMode = hostActions.uiModePref == "minimal"
    var settingsTab by rememberSaveable { mutableIntStateOf(4) } // 4: Giao diện, 0: Quyền, 1: Cập nhật, 2: Nhật ký, 3: Ngôn ngữ, 5: Chuột KVM
    val accountSyncSnap by client.accountSyncState.collectAsState()
    val hotspotState by client.hotspotState.collectAsState()
    val hasExternalNetwork by client.hasExternalNetwork.collectAsState()
    val usbCableActive by client.usbCableActive.collectAsState()
    val suppressHotspotPrompt by client.suppressOfflineHotspotPrompt.collectAsState()
    var hotspotPromptDismissed by rememberSaveable { mutableStateOf(false) }
    var hotspotPromptOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(
        hasExternalNetwork,
        hotspotState.active,
        state.connected,
        state.isActingAsHost,
        usbCableActive,
        suppressHotspotPrompt
    ) {
        if (state.connected || state.isActingAsHost || usbCableActive || suppressHotspotPrompt) {
            hotspotPromptOpen = false
            hotspotPromptDismissed = true
        } else if (!hasExternalNetwork && !hotspotState.active && !hotspotPromptDismissed) {
            hotspotPromptOpen = true
        } else if (hasExternalNetwork) {
            hotspotPromptDismissed = false
            if (!hotspotState.active) hotspotPromptOpen = false
        }
    }
    var showProjectDialog by remember { mutableStateOf(false) }
    var showAndroidSecondOnlyConfirm by remember { mutableStateOf(false) }
    var pendingAndroidWakePrompt by remember { mutableStateOf<Pair<DiscoveredHost, Pair<Boolean, String>>?>(null) }
    var showAuthScreen by rememberSaveable { mutableStateOf(false) }
    var projectDirectionDraft by rememberSaveable { mutableStateOf("win_to_android") }
    var syncAllDevicesLang by rememberSaveable { mutableStateOf(true) }
    var updateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var updateStatusText by remember { mutableStateOf("") }
    var downloadingUpdate by remember { mutableStateOf(false) }

    val appCtx = LocalContext.current.applicationContext
    val isPortrait = LocalConfiguration.current.screenHeightDp > LocalConfiguration.current.screenWidthDp
    var batteryPct by remember {
        val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 } ?: 100
        mutableIntStateOf(cap)
    }
    var hasBattery by remember {
        val sticky = runCatching {
            appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        mutableStateOf(sticky?.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true) ?: false)
    }
    var batteryCharging by remember { mutableStateOf(false) }

    DisposableEffect(appCtx) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent == null) return
                hasBattery = intent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                if (level >= 0) {
                    batteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
                }
                val st = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                batteryCharging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
            }
        }
        val sticky = runCatching {
            appCtx.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        sticky?.let {
            hasBattery = it.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)
            val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
            if (level >= 0) batteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
            val st = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            batteryCharging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        }
        onDispose { runCatching { appCtx.unregisterReceiver(receiver) } }
    }

    LaunchedEffect(Unit) {
        updateInfo = client.appUpdater.checkForUpdate()
        // Lightweight zero-traffic RF link check on startup (full 2.5MB speedtest only runs when user taps DUO logo!)
        speedSnapshot = NetworkSpeedMonitor.inspectQuickLink(appCtx)
        while (true) {
            kotlinx.coroutines.delay(60_000L)
            if (speedSnapshot.testedAtMs == 0L) {
                speedSnapshot = NetworkSpeedMonitor.inspectQuickLink(appCtx)
            }
        }
    }

    LaunchedEffect(tab, state.connected) {
        if (tab == 0 && state.connected) {
            client.refreshDisplayLayout()
        }
    }

    LaunchedEffect(isMinimalMode, tab) {
        if (isMinimalMode && tab == 1) {
            tab = 0
        }
    }

    LaunchedEffect(state.projectMode, state.projectDirection, state.streamActive, state.streamDirection, isMinimalMode) {
        if (state.projectDirection == "win_to_android" &&
            state.projectMode in listOf("duplicate", "extend", "second_only")
        ) {
            if (isMinimalMode) {
                tab = 0
                isDisplayFullscreen = true
            } else {
                tab = 1
                isDisplayFullscreen = true
            }
        } else if (state.projectMode == "source_only" && !state.streamActive) {
            isDisplayFullscreen = false
        }
    }

    val showMinimalDisplayOverlay = isMinimalMode && tab == 0 && isDisplayFullscreen
    val showChrome = !((isDisplayFullscreen && tab == 1) || showMinimalDisplayOverlay)
    val modalBlockingMainFocus = (!onboardingDone && !isMinimalMode) ||
        showProjectDialog ||
        showLangDialog ||
        showSpeedDialog ||
        showSettingsDialog ||
        showMinimalAccountDialog ||
        showSendInstallerDialog ||
        showAndroidSecondOnlyConfirm ||
        pendingAndroidWakePrompt != null

    val activeIntroOverlay by client.modeLoadingOverlay.collectAsState()
    val mainScreenIntroScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (activeIntroOverlay != null && !activeIntroOverlay!!.fadingOut) 0.985f else 1.0f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = if (activeIntroOverlay?.fadingOut == true) 2000 else 120,
            easing = androidx.compose.animation.core.FastOutSlowInEasing
        ),
        label = "mainScreenIntroFocusScale"
    )

    val triggerLogoSpeedTest: () -> Unit = {
        logoSpeedJob?.cancel()
        logoSpeedVisible = true
        logoSpeedTesting = true
        logoSpeedJob = logoSpeedScope.launch {
            val snap = runCatching { NetworkSpeedMonitor.runFullTest(appCtx) }.getOrNull()
            if (snap != null) speedSnapshot = snap
            logoSpeedTesting = false
            kotlinx.coroutines.delay(2000L)
            logoSpeedVisible = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (mainScreenIntroScale < 0.999f) {
                        Modifier.graphicsLayer {
                            scaleX = mainScreenIntroScale
                            scaleY = mainScreenIntroScale
                        }
                    } else Modifier
                )
                .focusProperties { canFocus = !modalBlockingMainFocus }
                .background(if (showChrome) DuoColors.Canvas else DuoColors.DarkStage)
                .then(
                    if (showChrome) Modifier.navigationBarsPadding()
                    else Modifier
                )
        ) {
            if (showChrome) {
                if (isMinimalMode) {
                    DuoMinimalTopBar(
                        isHost = state.isActingAsHost || hostClients.isNotEmpty(),
                        accountSync = accountSyncSnap,
                        updateAvailable = updateInfo?.updateAvailable == true,
                        hasBattery = hasBattery,
                        batteryPct = batteryPct,
                        batteryCharging = batteryCharging,
                        onLogoSpeedTest = triggerLogoSpeedTest,
                        onOpenAccount = { showMinimalAccountDialog = true },
                        onOpenSettings = {
                            settingsTab = 4
                            showSettingsDialog = true
                        }
                    )
                } else {
                    DuoAdvancedTopBar(
                        isPortrait = isPortrait,
                        client = client,
                        state = state,
                        strings = strings,
                        hostClients = hostClients,
                        hotspotState = hotspotState,
                        hasExternalNetwork = hasExternalNetwork,
                        tab = tab,
                        connectEntryFocus = connectEntryFocus,
                        filesEntryFocus = filesEntryFocus,
                        speedSnapshot = speedSnapshot,
                        screenOffMode = hostActions.screenOffMode,
                        updateInfo = updateInfo,
                        logEntries = logEntries,
                        installerSendState = installerSendState,
                        signedInAuth = authSession != null,
                        hasBattery = hasBattery,
                        batteryPct = batteryPct,
                        batteryCharging = batteryCharging,
                        onOpenProject = {
                            projectDirectionDraft = state.projectDirection
                            showProjectDialog = true
                        },
                        onOpenSpeed = { showSpeedDialog = true },
                        onLogoSpeedTest = triggerLogoSpeedTest,
                        onToggleScreenOff = { hostActions.onToggleScreenOffMode(!hostActions.screenOffMode) },
                        onOpenSettings = { showSettingsDialog = true },
                        onOpenSendInstaller = { showSendInstallerDialog = true },
                        onToggleAuthScreen = { showAuthScreen = !showAuthScreen }
                    )
                }

                DuoStatusBanners(
                    installerStatusBanner = installerStatusBanner,
                    updateStatusText = updateStatusText,
                    screenBlanked = state.screenBlanked,
                    projectSecondOnlyLabel = strings.projectSecondOnly,
                    onDismissInstallerBanner = { client.dismissInstallerStatusBanner() },
                    onDismissUpdateStatus = { updateStatusText = "" },
                    onRestoreBlankedScreen = {
                        client.restoreAndroidScreenBrightness()
                        client.requestProjectMode("duplicate", "android_to_win")
                    }
                )

                if (!isMinimalMode) {
                    Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(DuoColors.Hairline))
                }
            }

            if (showAuthScreen && authSession == null) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AuthScreen(
                        authManager = client.authManager,
                        discoveredHosts = discovered,
                        defaultRelayUrl = savedRelayUrl,
                        onVerified = {
                            showAuthScreen = false
                            tab = 0
                        },
                        onSkipToLan = {
                            showAuthScreen = false
                            tab = 0
                        }
                    )
                }
            } else {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        showMinimalDisplayOverlay -> DisplayScreen(
                            client = client,
                            state = state,
                            isFullscreen = true,
                            networkSpeedMbps = speedSnapshot.downloadMbps,
                            onToggleFullscreen = {
                                isDisplayFullscreen = false
                                tab = 0
                            }
                        )
                        tab == 0 -> DuoConnectTabHost(
                            isMinimalMode = isMinimalMode,
                            client = client,
                            state = state,
                            strings = strings,
                            langPref = langPref,
                            discovered = discovered,
                            hostClients = hostClients,
                            accountSyncSnap = accountSyncSnap,
                            accessibilityEnabled = accessibilityEnabled,
                            connectEntryFocus = connectEntryFocus,
                            onOpenAccessibility = hostActions.onOpenAccessibility,
                            onRunInBackground = hostActions.onRunInBackground,
                            onSelectTab = { nextTab, fs ->
                                if (isMinimalMode && nextTab == 1) {
                                    tab = 0
                                    isDisplayFullscreen = true
                                } else {
                                    tab = nextTab
                                    isDisplayFullscreen = fs
                                }
                            },
                            onOpenAccountDialog = { showMinimalAccountDialog = true },
                            onOpenProjectDialog = { dir ->
                                projectDirectionDraft = dir
                                showProjectDialog = true
                            },
                            onPendingWakePrompt = { pendingAndroidWakePrompt = it }
                        )
                        tab == 1 -> DisplayScreen(
                            client = client,
                            state = state,
                            isFullscreen = isDisplayFullscreen,
                            networkSpeedMbps = speedSnapshot.downloadMbps,
                            onToggleFullscreen = { isDisplayFullscreen = !isDisplayFullscreen }
                        )
                        tab == 2 -> DuoFilesTabHost(
                            client = client,
                            state = state,
                            strings = strings,
                            discovered = discovered,
                            filesEntryFocus = filesEntryFocus,
                            hostActions = hostActions,
                            onOpenSendInstaller = { showSendInstallerDialog = true }
                        )
                        tab == 3 -> DuoMusicTabHost(
                            isMinimalMode = isMinimalMode,
                            client = client,
                            state = state,
                            strings = strings,
                            hasExternalNetwork = hasExternalNetwork,
                            hotspotState = hotspotState,
                            hostActions = hostActions
                        )
                    }
                }

                if (showChrome) {
                    if (isMinimalMode) {
                        DuoMinimalBottomBar(
                            tab = tab,
                            streamActive = state.streamActive,
                            onSelectTab = { idx ->
                                isDisplayFullscreen = false
                                tab = idx
                            }
                        )
                    } else {
                        DuoAdvancedBottomBar(
                            tab = tab,
                            strings = strings,
                            onSelectTab = { idx ->
                                isDisplayFullscreen = false
                                tab = idx
                                if (idx == 0 || idx == 2) tabFocusEpoch++
                            },
                            onFocusUpToContent = { tabFocusEpoch++ }
                        )
                    }
                }
            }
        }

        com.duo.remote.ui.DuoLogoSpeedToastCard(
            visible = logoSpeedVisible,
            testing = logoSpeedTesting,
            snapshot = speedSnapshot,
            modifier = Modifier.align(Alignment.TopCenter)
        )

        DuoAppModalsHost(
            client = client,
            state = state,
            strings = strings,
            discovered = discovered,
            hotspotState = hotspotState,
            accountSyncSnap = accountSyncSnap,
            isMinimalMode = isMinimalMode,
            onboardingDone = onboardingDone,
            langPref = langPref,
            effectiveLangCode = effectiveLangCode,
            hostActions = hostActions,
            hotspotPromptOpen = hotspotPromptOpen,
            onDismissHotspotPrompt = {
                hotspotPromptDismissed = true
                hotspotPromptOpen = false
            },
            showMinimalAccountDialog = showMinimalAccountDialog,
            onDismissMinimalAccountDialog = { showMinimalAccountDialog = false },
            showSettingsDialog = showSettingsDialog,
            onDismissSettingsDialog = { showSettingsDialog = false },
            settingsTab = settingsTab,
            onChangeSettingsTab = { settingsTab = it },
            updateInfo = updateInfo,
            onUpdateInfo = { updateInfo = it },
            updateStatusText = updateStatusText,
            onUpdateStatusText = { updateStatusText = it },
            downloadingUpdate = downloadingUpdate,
            onDownloadingUpdate = { downloadingUpdate = it },
            showSpeedDialog = showSpeedDialog,
            speedSnapshot = speedSnapshot,
            onSpeedSnapshotChange = { speedSnapshot = it },
            onDismissSpeedDialog = { showSpeedDialog = false },
            showProjectDialog = showProjectDialog,
            projectDirectionDraft = projectDirectionDraft,
            onChangeProjectDirection = { projectDirectionDraft = it },
            onSelectProjectTabDisplay = {
                if (isMinimalMode) {
                    tab = 0
                    isDisplayFullscreen = true
                } else {
                    tab = 1
                }
            },
            onShowAndroidSecondOnlyConfirm = { showAndroidSecondOnlyConfirm = true },
            onDismissProjectDialog = { showProjectDialog = false },
            showAndroidSecondOnlyConfirm = showAndroidSecondOnlyConfirm,
            onDismissAndroidSecondOnlyConfirm = { showAndroidSecondOnlyConfirm = false },
            pendingAndroidWakePrompt = pendingAndroidWakePrompt,
            onDismissPendingAndroidWakePrompt = { pendingAndroidWakePrompt = null },
            showSendInstallerDialog = showSendInstallerDialog,
            onOpenSendInstallerDialog = { showSendInstallerDialog = true },
            onDismissSendInstallerDialog = { showSendInstallerDialog = false },
            onOpenSpeedDialog = { showSpeedDialog = true },
            showLangDialog = showLangDialog,
            onOpenLangDialog = { showLangDialog = true },
            onDismissLangDialog = { showLangDialog = false },
            syncAllDevicesLang = syncAllDevicesLang,
            onChangeSyncAllDevicesLang = { syncAllDevicesLang = it }
        )
    }
}
