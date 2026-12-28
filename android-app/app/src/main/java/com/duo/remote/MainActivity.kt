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
import com.duo.remote.ui.ConnectScreen
import com.duo.remote.ui.DisplayScreen
import com.duo.remote.ui.DuoColors
import com.duo.remote.ui.DuoHostUiActions
import com.duo.remote.ui.DuoHotspotSyncModal
import com.duo.remote.ui.DuoLogoMark
import com.duo.remote.ui.DuoSecondaryModals
import com.duo.remote.ui.DuoSettingsModal
import com.duo.remote.ui.DuoSpeakerAndIdentifyOverlays
import com.duo.remote.ui.DuoTheme
import com.duo.remote.ui.EmbeddedRdpScreen
import com.duo.remote.ui.FilesScreen
import com.duo.remote.ui.LogsScreen
import com.duo.remote.ui.MinimalAccountSyncDialog
import com.duo.remote.ui.MusicScreen
import com.duo.remote.ui.OnboardingOverlay
import com.duo.remote.ui.PermissionGateScreen
import com.duo.remote.ui.PermissionsPanelContent
import com.duo.remote.ui.ProjectDialog
import com.duo.remote.ui.SendInstallerDialog
import com.duo.remote.ui.SuperDeviceScreen
import com.duo.remote.ui.currentAndroidFormFactor
import com.duo.remote.core.SuperDeviceEngine
import com.duo.remote.ui.duoFocusRing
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
                runOnUiThread {
                    runCatching {
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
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
    val spatialCardTransparencyPct = hostActions.spatialCardTransparencyPct
    val onOpenAccessibility = hostActions.onOpenAccessibility
    val onRequestRuntimePermissions = hostActions.onRequestRuntimePermissions
    val onPickFiles = hostActions.onPickFiles
    val onPickStorageFolder = hostActions.onPickStorageFolder
    val onPickFolderToScanPackages = hostActions.onPickFolderToScanPackages
    val onLaunchPackageInstallerForUris = hostActions.onLaunchPackageInstallerForUris
    val onRunInBackground = hostActions.onRunInBackground
    val screenOffMode = hostActions.screenOffMode
    val onToggleScreenOffMode = hostActions.onToggleScreenOffMode
    val scope = rememberCoroutineScope()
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
    val hostActForTab = androidx.compose.ui.platform.LocalContext.current as? MainActivity
    val reqTabEpoch = hostActForTab?.requestedTabEpoch?.intValue ?: 0
    val reqTabTarget = hostActForTab?.requestedTabState?.intValue ?: -1
    LaunchedEffect(reqTabEpoch) {
        if (reqTabEpoch > 0 && reqTabTarget in 0..3) {
            tab = reqTabTarget
            isDisplayFullscreen = false
        }
    }

    val state by client.state.collectAsState()
    val embeddedRdpState by client.embeddedRdpState.collectAsState()
    if (embeddedRdpState.active) {
        EmbeddedRdpScreen(
            session = client.embeddedRdpSession,
            onClose = { client.disconnectEmbeddedRdp() }
        )
        return
    }
    val wifiDirectState by client.wifiDirect.state.collectAsState()
    val hotspotState by client.hotspotState.collectAsState()
    val hasExternalNetwork by client.hasExternalNetwork.collectAsState()
    val usbCableActive by client.usbCableActive.collectAsState()
    val usbHostLocked by client.usbHostLocked.collectAsState()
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
    val authSession by client.authManager.session.collectAsState()
    val savedRelayUrl by client.authManager.savedRelayUrl.collectAsState()
    val savedRemoteId by client.authManager.savedDeviceId.collectAsState()
    val discovered by client.discovery.hosts.collectAsState()
    val transfers by client.transfers.collectAsState()
    val windowsTracks by client.windowsTracks.collectAsState()
    val androidTracks by client.androidTracks.collectAsState()
    val logEntries by DuoLogger.entries.collectAsState()
    val incomingInstallerOffer by client.incomingInstallerOffer.collectAsState()
    val installerProgress by client.installerProgress.collectAsState()
    val installerStatusBanner by client.installerStatusBanner.collectAsState()
    val installerSendState by client.installerSendState.collectAsState()
    val bluetoothTargets by client.bluetoothTargets.collectAsState()

    LaunchedEffect(installerSendState.active, installerSendState.percent, installerSendState.completed) {
        if (!installerSendState.active && (installerSendState.completed || installerSendState.percent >= 100)) {
            kotlinx.coroutines.delay(1300L)
            client.resetInstallerSendProgress()
        }
    }
    val identifyOverlay by client.identifyOverlay.collectAsState()
    val displayLayout by client.displayLayout.collectAsState()
    val hostClients by client.hostClients.collectAsState()
    val pendingHostSecondOnly by client.pendingSecondOnlyConfirm.collectAsState()
    val fileReceivedToast by client.fileReceivedToast.collectAsState()
    val kvmCursor by client.kvmCursor.collectAsState()
    val showKeymapGuide3s by client.showKeymapGuide3s.collectAsState()
    val usbConnectPrompt by client.usbConnectPrompt.collectAsState()
    val customKeyBindings by client.prefsStore.customKeyBindings.collectAsState()
    val learningDpadSlot by client.learningDpadSlot.collectAsState()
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
    val customDownloadLabel by client.prefsStore.customDownloadLabel.collectAsState()
    val customDownloadTreeUri by client.prefsStore.customDownloadTreeUri.collectAsState()
    val langPref by client.prefsStore.langPref.collectAsState()
    val onboardingDone by client.prefsStore.onboardingDone.collectAsState()
    val strings = remember(langPref) { DuoPreferencesStore.stringsFor(langPref) }
    val effectiveLangCode = remember(langPref) { DuoPreferencesStore.resolveEffectiveCode(langPref).uppercase() }

    var showLangDialog by remember { mutableStateOf(false) }
    var showSpeedDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showSendInstallerDialog by remember { mutableStateOf(false) }
    var showMinimalAccountDialog by remember { mutableStateOf(false) }
    val isMinimalMode = hostActions.uiModePref == "minimal"
    var settingsTab by rememberSaveable { mutableIntStateOf(4) } // 4: Giao diện, 0: Quyền, 1: Cập nhật, 2: Nhật ký, 3: Ngôn ngữ, 5: Chuột KVM
    val accountSyncSnap by client.accountSyncState.collectAsState()
    val smartConnectingKey by client.smartConnectingKey.collectAsState()
    val smartStatusHint by client.smartStatusHint.collectAsState()
    val internetErrMsg by client.internetError.collectAsState()
    var showProjectDialog by remember { mutableStateOf(false) }
    var showAndroidSecondOnlyConfirm by remember { mutableStateOf(false) }
    var pendingAndroidWakePrompt by remember { mutableStateOf<Pair<DiscoveredHost, Pair<Boolean, String>>?>(null) }
    var prevProjectMode by remember { mutableStateOf("source_only") }
    var showAuthScreen by rememberSaveable { mutableStateOf(false) }
    var projectDirectionDraft by rememberSaveable { mutableStateOf("win_to_android") }
    var syncAllDevicesLang by rememberSaveable { mutableStateOf(true) }
    var updateInfo by remember { mutableStateOf<AppUpdateInfo?>(null) }
    var updateStatusText by remember { mutableStateOf("") }
    var downloadingUpdate by remember { mutableStateOf(false) }
    var speedSnapshot by remember { mutableStateOf(NetworkSpeedSnapshot(ratingLabel = "Đang đo...", testing = true)) }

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
        speedSnapshot = NetworkSpeedMonitor.runFullTest(appCtx)
        while (true) {
            kotlinx.coroutines.delay(90_000L)
            speedSnapshot = NetworkSpeedMonitor.runFullTest(appCtx)
        }
    }

    LaunchedEffect(tab, state.connected) {
        if (tab == 0 && state.connected) {
            client.refreshDisplayLayout()
        }
    }

    // Automatically transform HTC 5G Hub into Monitor #2 fullscreen whenever Project Mode activates,
    // AND automatically move secondary KVM devices to background with Recents task protection!
    LaunchedEffect(state.projectMode, state.projectDirection, state.streamActive, state.streamDirection) {
        if (state.projectDirection == "win_to_android" &&
            state.projectMode in listOf("duplicate", "extend", "second_only")
        ) {
            tab = 1
            isDisplayFullscreen = true
        } else if (state.projectMode == "source_only" && !state.streamActive) {
            isDisplayFullscreen = false
        }

        // KVM background hide/restore is driven directly by DuoClient.onKvmActiveChanged so
        // restore works immediately even when Compose is paused in the background.
        prevProjectMode = state.projectMode
    }

    val showChrome = !(isDisplayFullscreen && tab == 1)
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
    // Pure GPU-composited scale reveal (eliminates cold first-frame RenderEffect blur shader compilation lag on Android 12+!)
    val mainScreenIntroScale by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (activeIntroOverlay != null && !activeIntroOverlay!!.fadingOut) 0.985f else 1.0f,
        animationSpec = androidx.compose.animation.core.tween(
            durationMillis = if (activeIntroOverlay?.fadingOut == true) 2000 else 120,
            easing = androidx.compose.animation.core.FastOutSlowInEasing
        ),
        label = "mainScreenIntroFocusScale"
    )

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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            DuoLogoMark(isHost = state.isActingAsHost || hostClients.isNotEmpty())
                            Text(
                                text = "DUO",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 2.4.sp,
                                color = DuoColors.InkPrimary
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(
                                        1.dp,
                                        if (accountSyncSnap.signedIn) DuoColors.Accent.copy(alpha = 0.4f) else DuoColors.Hairline,
                                        CircleShape
                                    )
                                    .duoInteractive(CircleShape) { showMinimalAccountDialog = true }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (accountSyncSnap.signedIn) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(DuoColors.Accent)
                                    )
                                    Text(
                                        text = accountSyncSnap.identifier,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = DuoColors.InkPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 135.dp)
                                    )
                                } else {
                                    Icon(
                                        Icons.Default.VerifiedUser,
                                        contentDescription = null,
                                        tint = DuoColors.Accent,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = "Đăng nhập",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = DuoColors.InkPrimary
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(if (updateInfo?.updateAvailable == true) DuoColors.Accent else DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        settingsTab = 4
                                        showSettingsDialog = true
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.Settings,
                                    contentDescription = "Cài đặt",
                                    tint = if (updateInfo?.updateAvailable == true) DuoColors.OnAccent else DuoColors.InkPrimary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .padding(horizontal = if (isPortrait) 10.dp else 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (isPortrait) 5.dp else 8.dp)
                    ) {
                        val isLocalMusicHost = state.musicPlaying &&
                            state.currentTrack?.source == "android" &&
                            (!state.connected || state.currentTrack?.streamPath?.contains(client.stablePeerId) == true)
                        val isDeviceHost = state.isActingAsHost ||
                            state.actingAsAudioSyncHost ||
                            hostClients.isNotEmpty() ||
                            isLocalMusicHost
                        DuoLogoMark(isHost = isDeviceHost)
                        Text(
                            text = "DUO",
                            fontSize = if (isPortrait) 13.sp else 14.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = if (isPortrait) 1.6.sp else 2.6.sp,
                            maxLines = 1,
                            softWrap = false,
                            color = DuoColors.InkPrimary
                        )
                        val isHotspotIp: (String) -> Boolean = { ip ->
                            val clean = ip.trim()
                            clean.startsWith("192.168.137.") ||
                                clean.startsWith("192.168.43.") ||
                                clean.startsWith("192.168.49.")
                        }
                        var usbCount = 0
                        var wifiCount = 0
                        var hotspotCount = 0
                        if (state.connected) {
                            when {
                                state.transport.contains("USB", ignoreCase = true) ||
                                    state.hostIp == "127.0.0.1" ||
                                    state.hostIp == "localhost" ||
                                    state.hostIp.startsWith("192.168.42.") -> usbCount++
                                state.transport.contains("Hotspot", ignoreCase = true) ||
                                    state.transport.contains("Wi-Fi Direct", ignoreCase = true) ||
                                    isHotspotIp(state.hostIp) ||
                                    hotspotState.active ||
                                    !hasExternalNetwork -> hotspotCount++
                                else -> wifiCount++
                            }
                        }
                        hostClients.forEach { hc ->
                            val hip = hc.ip.trim()
                            when {
                                hip == "127.0.0.1" || hip == "localhost" || hip.startsWith("192.168.42.") -> usbCount++
                                isHotspotIp(hip) || hotspotState.active || !hasExternalNetwork -> hotspotCount++
                                else -> wifiCount++
                            }
                        }
                        if (isPortrait) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(1.dp),
                                horizontalAlignment = Alignment.Start
                            ) {
                                Text(
                                    text = "v${AppUpdater.CURRENT_VERSION}",
                                    fontSize = 9.sp,
                                    lineHeight = 10.sp,
                                    maxLines = 1,
                                    softWrap = false,
                                    color = DuoColors.InkMuted
                                )
                                DuoTransportStatusIcons(
                                    isHost = isDeviceHost,
                                    isConnected = state.connected || hostClients.isNotEmpty(),
                                    usbCount = usbCount,
                                    wifiCount = wifiCount,
                                    hotspotCount = hotspotCount,
                                    compact = true
                                )
                            }
                        } else {
                            Text(
                                text = "v${AppUpdater.CURRENT_VERSION}",
                                fontSize = 10.sp,
                                maxLines = 1,
                                softWrap = false,
                                color = DuoColors.InkMuted
                            )
                            DuoTransportStatusIcons(
                                isHost = isDeviceHost,
                                isConnected = state.connected || hostClients.isNotEmpty(),
                                usbCount = usbCount,
                                wifiCount = wifiCount,
                                hotspotCount = hotspotCount,
                                compact = false
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (isPortrait) 5.dp else 6.dp)
                    ) {
                        val topBarDownModifier = Modifier.focusProperties {
                            when (tab) {
                                0 -> down = connectEntryFocus
                                2 -> down = filesEntryFocus
                            }
                        }
                        // Windows Win+P Style Project Mode Button (icon-only on portrait)
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (state.projectMode != "source_only") DuoColors.ActivePillBg else DuoColors.Surface)
                                .border(
                                    1.dp,
                                    if (state.projectMode != "source_only") DuoColors.Accent else DuoColors.Hairline,
                                    CircleShape
                                )
                                .then(topBarDownModifier)
                                .duoInteractive(CircleShape) {
                                    projectDirectionDraft = state.projectDirection
                                    showProjectDialog = true
                                }
                                .padding(horizontal = if (isPortrait) 7.dp else 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Monitor,
                                contentDescription = strings.projectTitle,
                                tint = if (state.projectMode != "source_only") DuoColors.OnActivePill else DuoColors.Accent,
                                modifier = Modifier.size(14.dp)
                            )
                            if (!isPortrait) {
                                Text(
                                    text = strings.projectBtn,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (state.projectMode != "source_only") DuoColors.OnActivePill else DuoColors.InkPrimary
                                )
                            }
                        }

                        // Network Speedometer Button (Replaces Language Pill — icon turns Gray -> Orange with real speed/quality)
                        val gaugeColor = speedColorForScore(speedSnapshot.score)
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.2.dp, gaugeColor, CircleShape)
                                .then(topBarDownModifier)
                                .duoInteractive(CircleShape) { showSpeedDialog = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.Speed,
                                contentDescription = "Kiểm tra tốc độ mạng",
                                tint = gaugeColor,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        // Screen-Off Audio Mode Button (replaces (?) Guide which moved into Settings)
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(if (screenOffMode) Color(0xFF000000) else DuoColors.Surface)
                                .border(
                                    1.dp,
                                    if (screenOffMode) DuoColors.Accent else DuoColors.Hairline,
                                    CircleShape
                                )
                                .then(topBarDownModifier)
                                .duoInteractive(CircleShape) { onToggleScreenOffMode(!screenOffMode) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.Bedtime,
                                contentDescription = "Chế độ tắt màn hình (vẫn phát nhạc nền)",
                                tint = if (screenOffMode) DuoColors.Accent else DuoColors.InkPrimary,
                                modifier = Modifier.size(15.dp)
                            )
                        }

                        val hasUpdateOrError = (updateInfo?.updateAvailable == true) || logEntries.any { it.level == "ERROR" }
                        // Settings Gear Button (On Portrait, Gear color shows connection status: Gray = Disconnected, Orange = Connected!)
                        val portraitGearColor = when {
                            updateInfo?.updateAvailable == true -> DuoColors.Accent
                            isPortrait && state.connected -> DuoColors.Accent
                            isPortrait && !state.connected -> Color(0xFF8E8A82)
                            else -> DuoColors.Surface
                        }
                        val portraitGearIconColor = when {
                            updateInfo?.updateAvailable == true || (isPortrait && state.connected) -> DuoColors.OnAccent
                            isPortrait && !state.connected -> Color.White
                            else -> DuoColors.InkPrimary
                        }
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(portraitGearColor)
                                .border(1.dp, if (isPortrait) portraitGearColor else DuoColors.Hairline, CircleShape)
                                .then(topBarDownModifier)
                                .duoInteractive(CircleShape) { showSettingsDialog = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = if (state.connected) "Đã kết nối · Cài đặt" else "Chưa kết nối · Cài đặt",
                                tint = portraitGearIconColor,
                                modifier = Modifier.size(15.dp)
                            )
                            if (hasUpdateOrError && updateInfo?.updateAvailable != true) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = (-3).dp, y = 3.dp)
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(DuoColors.Accent)
                                )
                            }
                        }

                        // Paper-Plane DUO Installer Share Button (shows live % during transfer, returns to Paper Plane on finish!)
                        val sendingPct = when {
                            installerSendState.active || (installerSendState.percent in 1..99) -> installerSendState.percent
                            installerSendState.completed -> 100
                            else -> null
                        }
                        Box(
                            modifier = Modifier
                                .size(width = if (sendingPct != null) 42.dp else 28.dp, height = 28.dp)
                                .clip(CircleShape)
                                .background(if (sendingPct != null) Color(0xFFFFF4EE) else DuoColors.Surface)
                                .border(1.dp, if (sendingPct != null) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                                .then(topBarDownModifier)
                                .duoInteractive(CircleShape) { showSendInstallerDialog = true },
                            contentAlignment = Alignment.Center
                        ) {
                            if (sendingPct != null) {
                                Text(
                                    text = "$sendingPct%",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = DuoColors.Accent
                                )
                            } else {
                                Icon(
                                    Icons.AutoMirrored.Rounded.Send,
                                    contentDescription = "Gửi cài đặt DUO",
                                    tint = DuoColors.InkPrimary,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }

                        if (!isPortrait) {
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        if (authSession == null) showAuthScreen = !showAuthScreen
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (state.connected) DuoColors.Accent else Color(0xFFC5C0B7))
                                )
                                Text(
                                    text = if (state.connected) {
                                        "#${state.displaySlot} · ${state.transport}${if (state.rttMs > 0) " · ${state.rttMs}ms" else ""}"
                                    } else strings.standby,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = DuoColors.InkSecondary,
                                    maxLines = 1
                                )
                            }
                        }

                        // Local Device Battery % right after Connection Status at top-right (hidden on battery-less Android TVs)
                        if (hasBattery) {
                        Row(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .padding(horizontal = 7.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Icon(
                                if (batteryCharging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryStd,
                                contentDescription = "Pin",
                                tint = if (batteryCharging || batteryPct <= 20) DuoColors.Accent else DuoColors.InkPrimary,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "$batteryPct%",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (batteryPct <= 20 && !batteryCharging) DuoColors.Accent else DuoColors.InkPrimary,
                                maxLines = 1
                            )
                        }
                        }
                    }
                }
                }

            if (!installerStatusBanner.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(DuoColors.Accent)
                        .padding(horizontal = 18.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = installerStatusBanner.orEmpty(),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.OnAccent,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "✕",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.OnAccent,
                        modifier = Modifier
                            .duoInteractive(CircleShape) { client.dismissInstallerStatusBanner() }
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }

            if (updateStatusText.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(DuoColors.InkPrimary)
                        .padding(horizontal = 18.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(updateStatusText, fontSize = 11.sp, color = DuoColors.OnInkPrimary)
                    Text(
                        "Dismiss",
                        fontSize = 11.sp,
                        color = DuoColors.Accent,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.duoInteractive(CircleShape) { updateStatusText = "" }
                    )
                }
            }

            if (state.screenBlanked) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0A0A0A))
                        .duoInteractive(RoundedCornerShape(0.dp)) {
                            client.restoreAndroidScreenBrightness()
                            client.requestProjectMode("duplicate", "android_to_win")
                        }
                        .padding(horizontal = 18.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${strings.projectSecondOnly} (Dimmed)",
                        fontSize = 11.sp,
                        color = Color(0xFF9C9993)
                    )
                    Text(
                        "Tap to Restore",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.Accent
                    )
                }
            }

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
                when (tab) {
                    0 -> {
                        val showBatteryOverlayPref by client.prefsStore.showBatteryOverlay.collectAsState()
                        LaunchedEffect(langPref, showBatteryOverlayPref, accountSyncSnap.signedIn) {
                            if (accountSyncSnap.signedIn) {
                                client.pushAccountSettingsFromUi(
                                    language = langPref,
                                    showBatteryOverlay = showBatteryOverlayPref
                                )
                            }
                        }
                        if (isMinimalMode) {
                            val (selfW, selfH) = remember { client.getDeviceResolution() }
                            val superDevices = remember(state, hostClients, discovered, accountSyncSnap.devices) {
                                SuperDeviceEngine.buildAndroidSuperDevices(
                                    state = state,
                                    hostClients = hostClients,
                                    discoveredHosts = discovered,
                                    accountDevices = accountSyncSnap.devices,
                                    localPeerId = client.stablePeerId,
                                    localDeviceName = Build.MODEL ?: "Android"
                                )
                            }
                            SuperDeviceScreen(
                                selfName = Build.MODEL?.ifBlank { "Thiết bị này" } ?: "Thiết bị này",
                                selfFormFactor = currentAndroidFormFactor(selfW, selfH),
                                devices = superDevices,
                                connectingKey = smartConnectingKey,
                                statusHint = smartStatusHint,
                                internetError = internetErrMsg,
                                accountSync = accountSyncSnap,
                                activeControlLabel = if (state.streamActive && state.streamDirection == "win_to_android") {
                                    "Đang điều khiển ${state.hostName}"
                                } else "",
                                onReturnToControl = {
                                    tab = 1
                                    isDisplayFullscreen = false
                                },
                                onSmartConnect = { node ->
                                    client.smartConnectDevice(node, action = "control") {
                                        tab = 1
                                        isDisplayFullscreen = false
                                    }
                                },
                                onExtendScreen = { node ->
                                    client.smartConnectDevice(node, action = "extend") {
                                        tab = 1
                                        isDisplayFullscreen = true
                                    }
                                },
                                onSendFiles = { _ ->
                                    tab = 2
                                    isDisplayFullscreen = false
                                },
                                onDisconnectDevice = { node ->
                                    if (node.isActiveHostConnection) {
                                        client.disconnect()
                                    } else if (node.hostClient != null) {
                                        client.setHostClientMode(node.hostClient.peerId, "source_only")
                                    }
                                },
                                onRefreshScan = {
                                    client.discovery.sendProbe(clearDismissed = true)
                                    if (accountSyncSnap.signedIn) client.syncAccountNow()
                                },
                                onOpenAccountDialog = { showMinimalAccountDialog = true }
                            )
                        } else {
                        ConnectScreen(
                            strings = strings,
                            state = state,
                            wifiDirectState = wifiDirectState,
                            authSession = authSession,
                            savedRelayUrl = savedRelayUrl,
                            savedRemoteId = savedRemoteId,
                            savedInternetPeers = client.savedInternetPeers.collectAsState().value,
                            internetResolving = client.internetResolving.collectAsState().value,
                            internetError = client.internetError.collectAsState().value,
                            rdpStatusMessage = client.rdpStatusMessage.collectAsState().value,
                            rdpNeedsViewer = client.rdpNeedsViewerPrompt.collectAsState().value,
                            accountSync = accountSyncSnap,
                            onSignInAccount = { type, id, pw -> client.signInAccount(type, id, pw) },
                            onSignOutAccount = { client.signOutAccount() },
                            onSyncAccountNow = { client.syncAccountNow() },
                            onConnectAccountDeviceRdp = { dev -> client.connectAccountDeviceRdp(dev) },
                            onConnectAccountDeviceDuo = { dev ->
                                client.connectAccountDeviceDuo(dev)
                                tab = 1
                            },
                            onConnectAccountDeviceLan = { dev -> client.connectAccountDeviceLan(dev) },
                            discoveredHosts = discovered,
                        displayNodes = displayLayout,
                        hostClients = hostClients,
                        localPeerId = client.stablePeerId,
                        accessibilityEnabled = accessibilityEnabled,
                        onConnect = { ip, port -> client.connect(ip, port) },
                        onConnectInternetRdp = { devId, pass, rem ->
                            client.connectWindowsRdpByCode(devId, pass, rem)
                        },
                        onConnectInternetRemote = { devId, pass, rem ->
                            client.connectInternetRemote(devId, pass, rem)
                        },
                        onRemoveSavedInternetPeer = { devId ->
                            client.removeSavedInternetPeer(devId)
                        },
                        onClearInternetError = { client.clearInternetError() },
                        onOpenRdpStoreInstall = { client.openRdpViewerStore() },
                        onConnectGlobalRelay = { url, devId -> client.connectViaRelay(url, devId) },
                        onStartWifiDirectGroup = { client.wifiDirect.startDirectGroup() },
                        onScanWifiDirect = { client.wifiDirect.discoverPeers() },
                        onStopWifiDirect = { client.wifiDirect.stopGroup() },
                        onToggleNetMesh = { en -> client.toggleLocalNetSharing(en) },
                        onDisconnect = { client.disconnect() },
                        onSignOut = {
                            client.disconnect()
                            client.authManager.signOut()
                        },
                        onRefreshDiscovery = { client.discovery.sendProbe(clearDismissed = true) },
                        onRemoveHost = { ip -> client.removeDiscoveredHost(ip) },
                        onOpenAccessibilitySettings = onOpenAccessibility,
                        onGoToDisplayControlWin = {
                            tab = 1
                            if (!state.streamActive) client.startControlWindows()
                        },
                        onShareAndroidToWin = {
                            tab = 1
                            val (dw, dh) = client.getDeviceResolution()
                            val aspect = dw.toFloat() / dh.coerceAtLeast(1).toFloat()
                            val (tw, th) = if (dw >= dh) {
                                val w = dw.coerceAtMost(1600)
                                w to (w / aspect).toInt()
                            } else {
                                val h = dh.coerceAtMost(1600)
                                (h * aspect).toInt() to h
                            }
                            client.startShareAndroidToWindows(
                                PendingAndroidStreamReq(
                                    width = tw,
                                    height = th,
                                    fps = 60,
                                    bitrateMbps = 10f,
                                    includeAudio = true
                                )
                            )
                        },
                        onOpenProjectDialog = {
                            projectDirectionDraft = state.projectDirection
                            showProjectDialog = true
                        },
                        onWakeHost = { host ->
                            // Send wake immediately on tap (zero probe latency) while probing version in background
                            client.wakeWindowsHost(host, pushInstaller = false)
                            scope.launch {
                                val probed = client.probeHostVersion(host)
                                val installed = probed.first
                                val remoteVer = probed.second
                                val cmp = if (remoteVer.isNotBlank()) AppUpdater.compareSemVer(remoteVer, AppUpdater.CURRENT_VERSION) else -1
                                if (!installed || cmp < 0) {
                                    pendingAndroidWakePrompt = host to probed
                                }
                            }
                        },
                        onClaimHostOver = { ip, port ->
                            client.claimHostRoleOverPeer(ip, port)
                        },
                        onYieldHostToClient = { peerId ->
                            client.yieldHostRoleToClient(peerId)
                        },
                        onHostClientMode = { peerId, mode ->
                            client.setHostClientMode(peerId, mode)
                        },
                        onControlHostClient = { peerId ->
                            client.controlHostClient(peerId)
                            tab = 1
                        },
                        onOpenHostKvmStage = {
                            tab = 1
                        },
                        onRunInBackground = onRunInBackground,
                        contentEntryFocus = connectEntryFocus
                    )
                        }
                    }
                    1 -> DisplayScreen(
                        client = client,
                        state = state,
                        isFullscreen = isDisplayFullscreen,
                        onToggleFullscreen = { isDisplayFullscreen = !isDisplayFullscreen }
                    )
                    2 -> FilesScreen(
                        strings = strings,
                        state = state,
                        transfers = transfers,
                        discoveredHosts = discovered,
                        btTargets = bluetoothTargets,
                        downloadLocationLabel = customDownloadLabel,
                        hasCustomDownloadFolder = customDownloadTreeUri.isNotBlank(),
                        contentEntryFocus = filesEntryFocus,
                        onPickFilesToSend = { onPickFiles(null) },
                        onSendFilesToDuoTargets = { targets ->
                            onPickFiles { uris -> client.sendFilesToDuoTargets(uris, targets) }
                        },
                        onSendAppsToDuoTargets = { apps, fmt, targets, onStatus, onDone ->
                            client.sendInstalledAppsToDuoTargets(apps, fmt, targets, onStatus, onDone)
                        },
                        onScanBluetooth = {
                            if (!com.duo.remote.core.BluetoothShareHelper.hasBluetoothPermissions(appCtx)) {
                                onRequestRuntimePermissions()
                            } else {
                                client.scanBluetoothTargets()
                            }
                        },
                        onPickFilesBluetooth = { btMac, preferQuickShare ->
                            onPickFiles { uris ->
                                uris.forEach { client.sendUriViaBluetoothOrQuickShare(it, btMac, preferQuickShare) }
                            }
                        },
                        onOpenSendInstaller = { showSendInstallerDialog = true },
                        onPickStorageFolder = onPickStorageFolder,
                        onResetStorageFolder = { client.setCustomDownloadLocation(null, "Download/DUO") },
                        onOpenTransfer = { record -> client.openTransferFile(record) },
                        onInstallAppsBatch = { records -> client.installTransferAppsSequentially(records) },
                        onPickPackagesFromStorage = {
                            onPickFiles { uris -> onLaunchPackageInstallerForUris(uris) }
                        },
                        onScanFolderForPackages = { onScannedUri ->
                            onPickFolderToScanPackages(onScannedUri)
                        },
                        onInstallPackageUrisBatch = { uris -> client.installPackageUrisSequentially(uris) },
                        onShareTransfer = { record -> client.shareTransferWithApps(record) },
                        onDeleteTransfers = { ids -> client.deleteTransferFiles(ids, deleteLocalFile = true) },
                        onClearAllTransfers = { client.clearAllTransfers(deleteLocalFiles = true) }
                    )
                    3 -> MusicScreen(
                        strings = strings,
                        client = client,
                        state = state,
                        windowsTracks = windowsTracks,
                        androidTracks = androidTracks,
                        spatialCardTransparencyPct = spatialCardTransparencyPct,
                        hasExternalNetwork = hasExternalNetwork,
                        hotspotState = hotspotState,
                        onStartHotspotSync = { client.startHotspotSync() },
                        onStopHotspotSync = { client.stopHotspotSync() },
                        onOpenHotspotSettings = { ctxArg -> client.openSystemHotspotSettings(ctxArg) },
                        onRunInBackground = onRunInBackground
                    )
                }
            }

            if (showChrome) {
                if (isMinimalMode) {
                    val minimalTabs = buildList {
                        add(0 to "Thiết bị")
                        if (state.streamActive || tab == 1) add(1 to "Màn hình")
                        add(3 to "Âm thanh")
                        add(2 to "Tệp tin")
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(DuoColors.Canvas)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Row(
                            modifier = Modifier
                                .widthIn(max = 420.dp)
                                .fillMaxWidth()
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            minimalTabs.forEach { (idx, label) ->
                                val active = tab == idx
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(CircleShape)
                                        .background(if (active) DuoColors.ActivePillBg else Color.Transparent)
                                        .duoInteractive(CircleShape) {
                                            isDisplayFullscreen = false
                                            tab = idx
                                        }
                                        .padding(vertical = 9.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = if (active) DuoColors.OnActivePill else DuoColors.InkSecondary
                                    )
                                }
                            }
                        }
                    }
                } else {
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline)
                ) {
                    val narrowPortrait = maxWidth < 560.dp
                    val ultraCompact = maxWidth < 380.dp
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = if (narrowPortrait) 6.dp else 12.dp,
                                vertical = if (narrowPortrait) 6.dp else 8.dp
                            ),
                        horizontalArrangement = if (narrowPortrait) Arrangement.spacedBy(4.dp) else Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(
                            0 to ("01" to strings.navConnect),
                            1 to ("02" to strings.navDisplay),
                            2 to ("03" to strings.navFiles),
                            3 to ("04" to if (narrowPortrait && strings.navMusic.length > 10) "Âm thanh" else strings.navMusic)
                        ).forEach { (idx, pair) ->
                            val active = tab == idx
                            Row(
                                modifier = (if (narrowPortrait) Modifier.weight(1f) else Modifier)
                                    .clip(CircleShape)
                                    .background(if (active) DuoColors.ActivePillBg else Color.Transparent)
                                    .onPreviewKeyEvent { ev ->
                                        if (ev.type == KeyEventType.KeyDown && ev.key == Key.DirectionUp && (tab == 0 || tab == 2)) {
                                            tabFocusEpoch++
                                            true
                                        } else false
                                    }
                                    .duoInteractive(CircleShape) {
                                        isDisplayFullscreen = false
                                        tab = idx
                                        if (idx == 0 || idx == 2) tabFocusEpoch++
                                    }
                                    .padding(
                                        horizontal = if (ultraCompact) 4.dp else if (narrowPortrait) 4.dp else 14.dp,
                                        vertical = 8.dp
                                    ),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (!narrowPortrait) {
                                    Text(
                                        text = pair.first,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        softWrap = false,
                                        color = if (active) DuoColors.Accent else DuoColors.InkMuted
                                    )
                                    Spacer(Modifier.width(5.dp))
                                }
                                Text(
                                    text = pair.second,
                                    fontSize = if (ultraCompact) 10.sp else if (narrowPortrait) 11.sp else 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (active) DuoColors.OnActivePill else DuoColors.InkSecondary
                                )
                            }
                        }
                    }
                }
                }
            }
        }
        }

        if (hotspotPromptOpen) {
            DuoHotspotSyncModal(
                client = client,
                hotspotState = hotspotState,
                onRequestRuntimePermissions = onRequestRuntimePermissions,
                onDismiss = {
                    hotspotPromptDismissed = true
                    hotspotPromptOpen = false
                }
            )
        }

        if (showMinimalAccountDialog) {
            MinimalAccountSyncDialog(
                accountSync = accountSyncSnap,
                onSignIn = { type, id, pw -> client.signInAccount(type, id, pw) },
                onSignOut = { client.signOutAccount() },
                onSyncNow = { client.syncAccountNow() },
                onDismiss = { showMinimalAccountDialog = false }
            )
        }

        if (showSettingsDialog) {
            DuoSettingsModal(
                client = client,
                state = state,
                strings = strings,
                discovered = discovered,
                logEntries = logEntries,
                langPref = langPref,
                effectiveLangCode = effectiveLangCode,
                syncAllDevicesLang = syncAllDevicesLang,
                onChangeSyncAllDevicesLang = { syncAllDevicesLang = it },
                settingsTab = settingsTab,
                onChangeSettingsTab = { settingsTab = it },
                updateInfo = updateInfo,
                onUpdateInfo = { updateInfo = it },
                updateStatusText = updateStatusText,
                onUpdateStatusText = { updateStatusText = it },
                downloadingUpdate = downloadingUpdate,
                onDownloadingUpdate = { downloadingUpdate = it },
                hostActions = hostActions.copy(
                    onOpenSpeedTest = { showSpeedDialog = true },
                    onOpenSendInstaller = { showSendInstallerDialog = true }
                ),
                onDismiss = { showSettingsDialog = false }
            )
        }

        if (showSpeedDialog) {
            NetworkSpeedDialog(
                snapshot = speedSnapshot,
                onRetest = {
                    if (!speedSnapshot.testing) {
                        scope.launch {
                            speedSnapshot = speedSnapshot.copy(testing = true)
                            speedSnapshot = NetworkSpeedMonitor.runFullTest(appCtx)
                        }
                    }
                },
                onDismiss = { showSpeedDialog = false }
            )
        }

        val modeLoadingOverlay by client.modeLoadingOverlay.collectAsState()
        DuoSpeakerAndIdentifyOverlays(
            state = state,
            fileReceivedToast = fileReceivedToast,
            identifyOverlay = identifyOverlay,
            modeLoadingOverlay = modeLoadingOverlay,
            screenOffMode = screenOffMode,
            onToggleScreenOffMode = onToggleScreenOffMode,
            kvmCursor = kvmCursor,
            showKeymapGuide3s = showKeymapGuide3s,
            onboardingDone = onboardingDone,
            onDismissKeymapGuide = { client.dismissKeymapGuide3s() }
        )

        DuoSecondaryModals(
            client = client,
            state = state,
            strings = strings,
            discovered = discovered,
            bluetoothTargets = bluetoothTargets,
            incomingInstallerOffer = incomingInstallerOffer,
            installerProgress = installerProgress,
            installerSendState = installerSendState,
            showProjectDialog = showProjectDialog,
            projectDirectionDraft = projectDirectionDraft,
            onChangeProjectDirection = { projectDirectionDraft = it },
            onSelectProjectTabDisplay = { tab = 1 },
            onShowAndroidSecondOnlyConfirm = { showAndroidSecondOnlyConfirm = true },
            onDismissProjectDialog = { showProjectDialog = false },
            showAndroidSecondOnlyConfirm = showAndroidSecondOnlyConfirm,
            onDismissAndroidSecondOnlyConfirm = { showAndroidSecondOnlyConfirm = false },
            pendingHostSecondOnly = pendingHostSecondOnly,
            pendingAndroidWakePrompt = pendingAndroidWakePrompt,
            onDismissPendingAndroidWakePrompt = { pendingAndroidWakePrompt = null },
            usbConnectPrompt = if (isMinimalMode || usbHostLocked || state.isActingAsHost) null else usbConnectPrompt,
            showSendInstallerDialog = showSendInstallerDialog,
            onDismissSendInstallerDialog = { showSendInstallerDialog = false },
            onRequestRuntimePermissions = onRequestRuntimePermissions,
            onboardingDone = onboardingDone || isMinimalMode,
            langPref = langPref,
            customKeyBindings = customKeyBindings,
            learningDpadSlot = learningDpadSlot,
            showLangDialog = showLangDialog,
            onOpenLangDialog = { showLangDialog = true },
            onDismissLangDialog = { showLangDialog = false },
            syncAllDevicesLang = syncAllDevicesLang,
            onChangeSyncAllDevicesLang = { syncAllDevicesLang = it }
        )
    }
}

@Composable
private fun DuoTransportStatusIcons(
    isHost: Boolean,
    isConnected: Boolean,
    usbCount: Int,
    wifiCount: Int,
    hotspotCount: Int,
    compact: Boolean
) {
    val total = usbCount + wifiCount + hotspotCount
    val iconSize = if (compact) 9.5.dp else 12.dp
    val fontSize = if (compact) 9.sp else 10.sp
    val lineHeight = if (compact) 10.sp else 11.sp
    val activeOrange = DuoColors.Accent
    val disconnectedGray = Color(0xFF8E8A82)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp)
    ) {
        if (!isHost) {
            val (secIcon, secDesc) = when {
                !isConnected -> Icons.Rounded.LinkOff to "Chưa có kết nối"
                usbCount > 0 -> Icons.Rounded.Usb to "Đã kết nối với Host qua USB / Type-C"
                hotspotCount > 0 -> Icons.Rounded.WifiTethering to "Đã kết nối với Host qua Hotspot"
                else -> Icons.Rounded.Wifi to "Đã kết nối với Host qua Wi-Fi"
            }
            Icon(
                imageVector = secIcon,
                contentDescription = secDesc,
                tint = if (isConnected) activeOrange else disconnectedGray,
                modifier = Modifier.size(iconSize)
            )
        } else if (total == 0) {
            Icon(
                imageVector = Icons.Rounded.LinkOff,
                contentDescription = "Chưa có kết nối",
                tint = disconnectedGray,
                modifier = Modifier.size(iconSize)
            )
        } else {
            if (usbCount > 0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(1.5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Usb,
                        contentDescription = "USB ($usbCount)",
                        tint = activeOrange,
                        modifier = Modifier.size(iconSize)
                    )
                    Text(
                        text = "$usbCount",
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        color = activeOrange
                    )
                }
            }
            if (wifiCount > 0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(1.5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = "Wi-Fi ($wifiCount)",
                        tint = activeOrange,
                        modifier = Modifier.size(iconSize)
                    )
                    Text(
                        text = "$wifiCount",
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        color = activeOrange
                    )
                }
            }
            if (hotspotCount > 0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(1.5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WifiTethering,
                        contentDescription = "Hotspot ($hotspotCount)",
                        tint = activeOrange,
                        modifier = Modifier.size(iconSize)
                    )
                    Text(
                        text = "$hotspotCount",
                        fontSize = fontSize,
                        lineHeight = lineHeight,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        color = activeOrange
                    )
                }
            }
        }
    }
}
