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
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Monitor
import androidx.compose.material.icons.rounded.Speed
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import com.duo.remote.ui.DuoLogoMark
import com.duo.remote.ui.DuoTheme
import com.duo.remote.ui.FilesScreen
import com.duo.remote.ui.LogsScreen
import com.duo.remote.ui.MusicScreen
import com.duo.remote.ui.OnboardingOverlay
import com.duo.remote.ui.PermissionGateScreen
import com.duo.remote.ui.PermissionsPanelContent
import com.duo.remote.ui.ProjectDialog
import com.duo.remote.ui.SendInstallerDialog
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
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                DuoCaptureService.pendingResultCode = result.resultCode
                DuoCaptureService.pendingResultData = result.data
                val cb = pendingProjectionCallback
                pendingProjectionCallback = null
                DuoCaptureService.onReadyCallback = { cb?.invoke() }
                val svcIntent = Intent(this, DuoCaptureService::class.java)
                ContextCompat.startForegroundService(this, svcIntent)
            } else {
                pendingProjectionCallback = null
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
        val intentUsbPrompt = intent?.getStringExtra("usb_prompt") == "1"
        if (intentUsbPrompt) {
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

        setContent {
            val duoPrefs = remember { getSharedPreferences("duo_prefs", MODE_PRIVATE) }
            var themeModePref by remember {
                mutableStateOf(duoPrefs.getString("theme_mode", "light") ?: "light")
            }
            var autoStartBootPref by remember {
                mutableStateOf(duoPrefs.getBoolean("auto_start_on_boot", true))
            }
            var spatialCardTransparencyPct by remember {
                mutableStateOf(duoPrefs.getInt("spatial_card_transparency_pct", 50).coerceIn(0, 100))
            }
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
                    DuoAndroidApp(
                        client = client,
                        themeModePref = themeModePref,
                        onChangeThemeMode = { mode ->
                            themeModePref = mode
                            duoPrefs.edit().putString("theme_mode", mode).apply()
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("wake_screen", false)) {
            wakeActivityWindow()
        }
        val intentRelay = intent.getStringExtra("relay")
        val intentDeviceId = intent.getStringExtra("deviceId")
        val intentHost = intent.getStringExtra("host")
        val intentUsbPrompt = intent.getStringExtra("usb_prompt") == "1"
        if (intentUsbPrompt) {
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

    override fun dispatchKeyEvent(event: AndroidKeyEvent): Boolean {
        if (event.action == AndroidKeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (::client.isInitialized && client.consumeLearningDpadKey(event.keyCode)) {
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
    themeModePref: String,
    onChangeThemeMode: (String) -> Unit,
    autoStartBoot: Boolean,
    onToggleAutoStartBoot: (Boolean) -> Unit,
    spatialCardTransparencyPct: Int,
    onChangeSpatialCardTransparency: (Int) -> Unit,
    onOpenAccessibility: () -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onPickFiles: (((List<Uri>) -> Unit)?) -> Unit,
    onPickStorageFolder: () -> Unit,
    onPickFolderToScanPackages: ((Uri) -> Unit) -> Unit = {},
    onLaunchPackageInstallerForUris: (List<Uri>) -> Unit = {},
    onRunInBackground: () -> Unit,
    screenOffMode: Boolean = false,
    onToggleScreenOffMode: (Boolean) -> Unit = {},
    onSetRecentsLock: (Boolean) -> Unit
) {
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

    val state by client.state.collectAsState()
    val wifiDirectState by client.wifiDirect.state.collectAsState()
    val hotspotState by client.hotspotState.collectAsState()
    val hasExternalNetwork by client.hasExternalNetwork.collectAsState()
    var hotspotPromptDismissed by rememberSaveable { mutableStateOf(false) }
    var hotspotPromptOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(hasExternalNetwork, hotspotState.active) {
        if (!hasExternalNetwork && !hotspotState.active && !hotspotPromptDismissed) {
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
    val accessibilityEnabled by DuoAccessibilityService.isServiceEnabled.collectAsState()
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
    var settingsTab by rememberSaveable { mutableIntStateOf(0) } // 0: Quyền, 1: Cập nhật, 2: Nhật ký, 3: Ngôn ngữ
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
    val modalBlockingMainFocus = !onboardingDone ||
        showProjectDialog ||
        showLangDialog ||
        showSpeedDialog ||
        showSettingsDialog ||
        showSendInstallerDialog ||
        showAndroidSecondOnlyConfirm ||
        pendingAndroidWakePrompt != null

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .focusProperties { canFocus = !modalBlockingMainFocus }
                .background(if (showChrome) DuoColors.Canvas else DuoColors.DarkStage)
                .then(
                    if (showChrome) Modifier.navigationBarsPadding()
                    else Modifier
                )
        ) {
            if (showChrome) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .padding(horizontal = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val isLocalMusicHost = state.musicPlaying &&
                            state.currentTrack?.source == "android" &&
                            (!state.connected || state.currentTrack?.streamPath?.contains(client.stablePeerId) == true)
                        DuoLogoMark(
                            isHost = state.isActingAsHost ||
                                state.actingAsAudioSyncHost ||
                                hostClients.isNotEmpty() ||
                                isLocalMusicHost
                        )
                        Text(
                            text = "DUO",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.6.sp,
                            color = DuoColors.InkPrimary
                        )
                        Text(
                            text = "v${AppUpdater.CURRENT_VERSION}",
                            fontSize = 10.sp,
                            color = DuoColors.InkMuted
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                                .background(if (state.projectMode != "source_only") DuoColors.InkPrimary else DuoColors.Surface)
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
                                .padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                Icons.Rounded.Monitor,
                                contentDescription = strings.projectTitle,
                                tint = DuoColors.Accent,
                                modifier = Modifier.size(14.dp)
                            )
                            if (!isPortrait) {
                                Text(
                                    text = strings.projectBtn,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (state.projectMode != "source_only") Color.White else DuoColors.InkPrimary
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
                                    } else if (authSession == null) strings.verifyFirst
                                    else strings.standby,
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

            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(DuoColors.Hairline))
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
                    0 -> ConnectScreen(
                        strings = strings,
                        state = state,
                        wifiDirectState = wifiDirectState,
                        authSession = authSession,
                        savedRelayUrl = savedRelayUrl,
                        savedRemoteId = savedRemoteId,
                        discoveredHosts = discovered,
                        displayNodes = displayLayout,
                        hostClients = hostClients,
                        localPeerId = client.stablePeerId,
                        accessibilityEnabled = accessibilityEnabled,
                        onConnect = { ip, port -> client.connect(ip, port) },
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
                            3 to ("04" to strings.navMusic)
                        ).forEach { (idx, pair) ->
                            val active = tab == idx
                            Row(
                                modifier = (if (narrowPortrait) Modifier.weight(1f) else Modifier)
                                    .clip(CircleShape)
                                    .background(if (active) DuoColors.InkPrimary else Color.Transparent)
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
                                        horizontal = if (ultraCompact) 4.dp else if (narrowPortrait) 6.dp else 14.dp,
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
                                    fontSize = if (ultraCompact) 8.5.sp else if (narrowPortrait) 9.5.sp else 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (active) DuoColors.Surface else DuoColors.InkSecondary
                                )
                            }
                        }
                    }
                }
            }
        }
        }

        if (hotspotPromptOpen) {
            val activityCtx = androidx.compose.ui.platform.LocalContext.current
            Dialog(
                onDismissRequest = {
                    hotspotPromptDismissed = true
                    hotspotPromptOpen = false
                },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.92f)
                        .widthIn(max = 500.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF161619))
                        .border(1.5.dp, DuoColors.Accent, RoundedCornerShape(22.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Không có mạng — Bật HotspotSync?",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF282830))
                                .duoInteractive(CircleShape) {
                                    hotspotPromptDismissed = true
                                    hotspotPromptOpen = false
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Đóng", tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }
                    Text(
                        text = "DUO phát hiện máy hiện không có Internet, Wi-Fi, 4G/5G hay mạng dây. Bật HotspotSync để thiết bị Host này tự tạo Wi-Fi cục bộ cho các thiết bị khác kết nối và dùng đầy đủ mọi tính năng (điều khiển, chiếu màn hình, gửi tệp, gửi App, Truyền âm thanh...).",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = Color(0xFFD4D4DC)
                    )
                    if (hotspotState.active) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF101014))
                                .border(1.dp, DuoColors.Accent.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("HotspotSync đang phát", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF4ADE80))
                            Text("SSID: ${hotspotState.ssid}", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text("Mật khẩu: ${hotspotState.password}", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text("IP Host: ${hotspotState.hostIp}:19843", fontSize = 11.5.sp, color = Color(0xFFB4B4BE))
                        }
                    } else if (!hotspotState.error.isNullOrBlank()) {
                        Text(
                            text = hotspotState.error!!,
                            fontSize = 11.5.sp,
                            color = Color(0xFFFCA5A5)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (hotspotState.active) {
                            Button(
                                onClick = { client.stopHotspotSync() },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF282830), contentColor = Color.White),
                                shape = CircleShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Tắt Hotspot", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Button(
                                onClick = {
                                    hotspotPromptDismissed = true
                                    hotspotPromptOpen = false
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                                shape = CircleShape,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Dùng DUO ngay", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Button(
                                onClick = {
                                    hotspotPromptDismissed = true
                                    hotspotPromptOpen = false
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF282830), contentColor = Color.White),
                                shape = CircleShape,
                                modifier = Modifier.weight(0.85f)
                            ) {
                                Text("Để sau", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Button(
                                onClick = { client.startHotspotSync() },
                                enabled = !hotspotState.starting,
                                colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                                shape = CircleShape,
                                modifier = Modifier.weight(1.25f)
                            ) {
                                Text(
                                    if (hotspotState.starting) "Đang tạo..." else "Bật HotspotSync",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    if (!hotspotState.active && !hotspotState.error.isNullOrBlank()) {
                        if (hotspotState.error!!.contains("GPS", ignoreCase = true)) {
                            Button(
                                onClick = { client.openSystemLocationSettings(activityCtx) },
                                colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Mở Cài đặt Vị trí (GPS)", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        } else if (hotspotState.error!!.contains("quyền", ignoreCase = true) ||
                            hotspotState.error!!.contains("Permission", ignoreCase = true)
                        ) {
                            Button(
                                onClick = {
                                    onRequestRuntimePermissions()
                                    client.startHotspotSync()
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent),
                                shape = CircleShape,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Cấp quyền Vị trí / Wi-Fi & Thử lại", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Button(
                            onClick = { client.openSystemHotspotSettings(activityCtx) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF282830), contentColor = Color.White),
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Mở Cài đặt Điểm phát sóng hệ thống", fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }

        if (showSettingsDialog) {
            Dialog(
                onDismissRequest = { showSettingsDialog = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val logExporter = remember { DuoLogExporter(ctx.applicationContext) }
                val resolvedWinHost = remember(state.connected, state.hostIp, state.remoteOs, discovered) {
                    when {
                        state.connected && state.remoteOs == "windows" && state.hostIp.isNotBlank() ->
                            state.hostIp to state.hostPort
                        else -> {
                            val winHost = discovered.firstOrNull { it.os == "windows" && it.ip.isNotBlank() }
                            if (winHost != null) winHost.ip to winHost.port else null
                        }
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.94f)
                        .widthIn(max = 780.dp)
                        .fillMaxHeight(0.86f)
                        .clip(RoundedCornerShape(24.dp))
                        .background(DuoColors.Canvas)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(18.dp))
                            Text(
                                text = "Cài đặt",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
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
                                    .background(Color(0xFF0B0B0D))
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        showSettingsDialog = false
                                        client.prefsStore.reopenOnboarding()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Rounded.HelpOutline,
                                    contentDescription = strings.guideKicker,
                                    tint = DuoColors.Accent,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = "Hướng dẫn",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .size(30.dp)
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) { showSettingsDialog = false },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "Đóng", tint = DuoColors.InkPrimary, modifier = Modifier.size(15.dp))
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(
                            0 to "Quyền",
                            1 to "Cập nhật",
                            2 to "Nhật ký",
                            3 to "Ngôn ngữ",
                            4 to "Giao diện"
                        ).forEach { (idx, label) ->
                            val selected = settingsTab == idx
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(CircleShape)
                                    .background(if (selected) DuoColors.InkPrimary else DuoColors.Surface)
                                    .border(
                                        1.dp,
                                        if (selected) DuoColors.Accent else DuoColors.Hairline,
                                        CircleShape
                                    )
                                    .duoInteractive(CircleShape) { settingsTab = idx }
                                    .padding(horizontal = 4.dp, vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) DuoColors.Surface else DuoColors.InkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (settingsTab) {
                            0 -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    PermissionsPanelContent(
                                        onRequestRuntimePermissions = onRequestRuntimePermissions,
                                        autoCompleteOnAllGranted = false
                                    )
                                }
                            }
                            1 -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(18.dp))
                                            .background(DuoColors.Surface)
                                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(18.dp))
                                            .padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            text = "PHIÊN BẢN HIỆN TẠI: v${AppUpdater.CURRENT_VERSION}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = DuoColors.Accent,
                                            letterSpacing = 1.sp
                                        )
                                        Text(
                                            text = if (updateInfo?.updateAvailable == true) {
                                                "Có bản cập nhật mới v${updateInfo?.latestVersion} sẵn sàng tải về"
                                            } else {
                                                updateStatusText.ifBlank { "Ứng dụng đang ở phiên bản mới nhất." }
                                            },
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = DuoColors.InkPrimary
                                        )
                                        if (!updateInfo?.releaseNotes.isNullOrBlank()) {
                                            Text(
                                                text = updateInfo?.releaseNotes.orEmpty(),
                                                fontSize = 12.sp,
                                                color = DuoColors.InkSecondary
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Button(
                                                onClick = {
                                                    if (downloadingUpdate) return@Button
                                                    scope.launch {
                                                        updateStatusText = "Đang kiểm tra bản mới..."
                                                        val info = client.appUpdater.checkForUpdate()
                                                        updateInfo = info
                                                        updateStatusText = if (info.updateAvailable) {
                                                            "Tìm thấy bản mới v${info.latestVersion}!"
                                                        } else {
                                                            "Đã ở bản mới nhất (v${info.currentVersion})"
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.weight(1f).height(42.dp).duoFocusRing(CircleShape),
                                                shape = CircleShape,
                                                border = BorderStroke(1.dp, DuoColors.Accent),
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = Color(0xFF000000),
                                                    contentColor = DuoColors.Accent
                                                )
                                            ) {
                                                Text("Kiểm tra bản mới", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = DuoColors.Accent)
                                            }
                                            if (updateInfo?.updateAvailable == true && !updateInfo?.apkDownloadUrl.isNullOrBlank()) {
                                                Button(
                                                    onClick = {
                                                        val url = updateInfo?.apkDownloadUrl.orEmpty()
                                                        val ver = updateInfo?.latestVersion.orEmpty()
                                                        if (downloadingUpdate || url.isBlank()) return@Button
                                                        scope.launch {
                                                            downloadingUpdate = true
                                                            updateStatusText = "Đang tải v$ver..."
                                                            val res = client.appUpdater.downloadAndInstallApk(url) { pct ->
                                                                updateStatusText = "Đang tải v$ver · $pct%"
                                                            }
                                                            downloadingUpdate = false
                                                            updateStatusText = if (res.isSuccess) "Đã tải xong v$ver — mở cài đặt"
                                                            else "Lỗi tải: ${res.exceptionOrNull()?.message}"
                                                        }
                                                    },
                                                    modifier = Modifier.weight(1f).height(42.dp).duoFocusRing(CircleShape),
                                                    shape = CircleShape,
                                                    colors = ButtonDefaults.buttonColors(
                                                        containerColor = DuoColors.Accent,
                                                        contentColor = DuoColors.OnAccent
                                                    )
                                                ) {
                                                    Text(
                                                        if (downloadingUpdate) "Đang tải..." else "Tải & Cài v${updateInfo?.latestVersion}",
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = DuoColors.OnAccent
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            2 -> {
                                LogsScreen(
                                    strings = strings,
                                    entries = logEntries,
                                    logExporter = logExporter,
                                    windowsHostIp = resolvedWinHost?.first,
                                    windowsPort = resolvedWinHost?.second ?: DuoProtocol.HUB_PORT
                                )
                            }
                            3 -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "${strings.languageTitle} ($effectiveLangCode)",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = DuoColors.InkPrimary
                                    )
                                    DUO_LANG_OPTIONS.forEach { opt ->
                                        val selected = langPref == opt.code
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(if (selected) DuoColors.InkPrimary else DuoColors.Surface)
                                                .border(
                                                    1.dp,
                                                    if (selected) DuoColors.Accent else DuoColors.Hairline,
                                                    RoundedCornerShape(12.dp)
                                                )
                                                .duoInteractive(RoundedCornerShape(12.dp)) {
                                                    client.setLanguage(opt.code, syncAllDevices = syncAllDevicesLang)
                                                }
                                                .padding(horizontal = 14.dp, vertical = 10.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = opt.nativeLabel,
                                                fontSize = 13.sp,
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (selected) DuoColors.Surface else DuoColors.InkPrimary
                                            )
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(
                                                    text = opt.shortLabel,
                                                    fontSize = 11.sp,
                                                    color = if (selected) Color(0xFFBDBAB4) else DuoColors.InkMuted
                                                )
                                                if (selected) {
                                                    Icon(
                                                        Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        tint = DuoColors.Accent,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(12.dp))
                                            .duoInteractive(RoundedCornerShape(12.dp)) { syncAllDevicesLang = !syncAllDevicesLang }
                                            .padding(vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(
                                            checked = syncAllDevicesLang,
                                            onCheckedChange = { syncAllDevicesLang = it },
                                            colors = CheckboxDefaults.colors(checkedColor = DuoColors.Accent)
                                        )
                                        Text(
                                            text = strings.syncAllDevices,
                                            fontSize = 12.sp,
                                            color = DuoColors.InkSecondary
                                        )
                                    }
                                }
                            }
                            4 -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(DuoColors.Surface)
                                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "CHẾ ĐỘ GIAO DIỆN (DARK MODE)",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            letterSpacing = 1.sp,
                                            color = DuoColors.Accent
                                        )
                                        listOf(
                                            "light" to "Sáng (Light) — Nền kem ấm",
                                            "dark" to "Tối (Dark) — Nền than tối dịu mắt",
                                            "system" to "Theo hệ thống — Tự động theo Android"
                                        ).forEach { (mode, title) ->
                                            val selected = themeModePref == mode
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(if (selected) DuoColors.InkPrimary else DuoColors.Canvas)
                                                    .border(
                                                        1.dp,
                                                        if (selected) DuoColors.Accent else DuoColors.Hairline,
                                                        RoundedCornerShape(12.dp)
                                                    )
                                                    .duoInteractive(RoundedCornerShape(12.dp)) { onChangeThemeMode(mode) }
                                                    .padding(horizontal = 12.dp, vertical = 11.dp),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = title,
                                                    fontSize = 12.5.sp,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (selected) DuoColors.Surface else DuoColors.InkPrimary
                                                )
                                                if (selected) {
                                                    Icon(
                                                        Icons.Rounded.Check,
                                                        contentDescription = null,
                                                        tint = DuoColors.Accent,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    // 2D Spatial Speaker Card Transparency
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(DuoColors.Surface)
                                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "BỐ TRÍ LOA 2D · ĐỘ TRONG SUỐT THẺ THIẾT BỊ",
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                letterSpacing = 0.8.sp,
                                                color = DuoColors.Accent,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .clip(CircleShape)
                                                    .background(DuoColors.Canvas)
                                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                                    .duoInteractive(CircleShape) { onChangeSpatialCardTransparency(50) }
                                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                                            ) {
                                                Text("50%", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                                            }
                                        }
                                        Text(
                                            text = "Độ trong suốt nền thẻ thiết bị xung quanh: ${spatialCardTransparencyPct}% (vị trí tai nghe 0,0 giữ màu đen đặc).",
                                            fontSize = 11.sp,
                                            color = DuoColors.InkSecondary
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text("0%", fontSize = 10.sp, color = DuoColors.InkMuted)
                                            Slider(
                                                value = spatialCardTransparencyPct.toFloat(),
                                                onValueChange = { v ->
                                                    val snapped = ((v / 5f).toInt() * 5).coerceIn(0, 100)
                                                    onChangeSpatialCardTransparency(snapped)
                                                },
                                                valueRange = 0f..100f,
                                                modifier = Modifier.weight(1f).height(26.dp),
                                                colors = SliderDefaults.colors(
                                                    thumbColor = DuoColors.Accent,
                                                    activeTrackColor = DuoColors.Accent,
                                                    inactiveTrackColor = DuoColors.Hairline
                                                )
                                            )
                                            Text("100%", fontSize = 10.sp, color = DuoColors.InkMuted)
                                        }
                                        // Live mini preview
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(54.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(DuoColors.Canvas2DGrey)
                                                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                                                .padding(horizontal = 12.dp),
                                            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(0xFF0B0B0B))
                                                    .border(1.8.dp, DuoColors.Accent, CircleShape),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text("0,0", fontSize = 8.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(Color(0xFF151517).copy(alpha = (100 - spatialCardTransparencyPct) / 100f))
                                                    .border(1.5.dp, DuoColors.Accent, RoundedCornerShape(10.dp))
                                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                Text(
                                                    "Loa · Trong suốt ${spatialCardTransparencyPct}%",
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            }
                                        }
                                    }

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(DuoColors.Surface)
                                            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(16.dp))
                                            .duoInteractive(RoundedCornerShape(16.dp)) { onToggleAutoStartBoot(!autoStartBoot) }
                                            .padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = "Khởi động cùng Android",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = DuoColors.InkPrimary
                                            )
                                            Text(
                                                text = "Tự chạy nền & chờ kết nối ngay khi mở máy.",
                                                fontSize = 11.sp,
                                                color = DuoColors.InkSecondary
                                            )
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Box(
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .background(if (autoStartBoot) DuoColors.Accent else DuoColors.Subtle)
                                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Text(
                                                text = if (autoStartBoot) "BẬT" else "TẮT",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (autoStartBoot) Color.White else DuoColors.InkSecondary
                                            )
                                        }
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }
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

        // Consent-Based Incoming Installer Push Dialog (only downloads & installs when user explicitly accepts!)
        incomingInstallerOffer?.let { offer ->
            val prog = installerProgress
            val busy = prog?.status == "downloading" || prog?.status == "launching"
            Dialog(onDismissRequest = { if (!busy) client.respondToInstallerOffer(false) }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "YÊU CẦU NHẬN BỘ CÀI ĐẶT DUO",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = "${offer.fromDeviceName} muốn gửi file cài đặt",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                    val sizeTxt = if (offer.sizeBytes > 0L) {
                        " (${String.format(java.util.Locale.US, "%.1f", offer.sizeBytes / 1048576.0)} MB)"
                    } else ""
                    Text(
                        text = "Thiết bị ${offer.fromDeviceName} (${offer.fromIp}) vừa đánh thức máy bạn và muốn gửi ${offer.fileName}$sizeTxt. Nếu bạn đồng ý, file sẽ được tải trực tiếp và mở trình cài đặt.",
                        fontSize = 12.5.sp,
                        color = DuoColors.InkSecondary
                    )

                    if (prog != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val label = when (prog.status) {
                                "downloading" -> "Đang tải xuống... ${prog.percent}% (${String.format(java.util.Locale.US, "%.1f", prog.speedMBps)} MB/s)"
                                "launching" -> "Đã tải xong — đang mở trình cài đặt..."
                                "done" -> "✓ Đã mở trình cài đặt!"
                                else -> "Lỗi: ${prog.error}"
                            }
                            Text(text = label, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp)
                                    .clip(CircleShape)
                                    .background(DuoColors.Canvas)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth((prog.percent / 100f).coerceIn(0f, 1f))
                                        .height(7.dp)
                                        .clip(CircleShape)
                                        .background(if (prog.status == "error") DuoColors.Accent else DuoColors.InkPrimary)
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape, enabled = !busy) {
                                    client.respondToInstallerOffer(false)
                                }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Từ chối", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Accent)
                                .duoInteractive(CircleShape, enabled = !busy) {
                                    client.respondToInstallerOffer(true)
                                }
                                .padding(vertical = 11.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("✓ Đồng ý & Cài đặt", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }
        }

        // 2-Second Gray Top-Center File Received Notification Toast (visible even in Fullscreen Secondary Display!)
        val fileToastMsg = fileReceivedToast
        if (!fileToastMsg.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 14.dp, start = 16.dp, end = 16.dp)
                    .clip(CircleShape)
                    .background(Color(0xEB3C3C44))
                    .border(1.dp, Color(0xFF5A5A64), CircleShape)
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Text(
                    text = fileToastMsg,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 3-Second Identify Display Overlay (solid BLACK background so text is always crisp in Darkmode & Lightmode!)
        val idOverlay = identifyOverlay
        if (idOverlay != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xE6000000)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color(0xFF000000))
                        .border(2.5.dp, DuoColors.Accent, RoundedCornerShape(28.dp))
                        .padding(horizontal = 48.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${idOverlay.displayIndex}",
                        fontSize = 96.sp,
                        fontWeight = FontWeight.Black,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = idOverlay.customName,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Text(
                        text = "${idOverlay.width} × ${idOverlay.height} · ${idOverlay.refreshRate} Hz",
                        fontSize = 14.sp,
                        color = Color(0xFFCBC6BE)
                    )
                }
            }
        }

        // Auto Black Screen + Orange-Framed Speaker HUD when acting as a Secondary Speaker for Host in Music/Audio mode
        val isSecondarySpeakerPlaying = state.connected &&
            !state.isActingAsHost &&
            !state.streamActive &&
            (state.musicPlaying || state.liveAudioDirection == "win_to_android")
        var speakerHudDismissed by remember { mutableStateOf(false) }
        LaunchedEffect(isSecondarySpeakerPlaying) {
            if (isSecondarySpeakerPlaying) {
                speakerHudDismissed = false
            }
        }
        val resolvedSpeakerRole = remember(state.speakerPositionRole, state.displaySlot) {
            if (state.speakerPositionRole.isNotBlank()) {
                state.speakerPositionRole
            } else {
                val idx = (state.displaySlot - 2).coerceAtLeast(0)
                val (dx, dy) = com.duo.remote.media.SpatialAudioEngine.defaultSpeakerPosition(false, idx)
                com.duo.remote.media.SpatialAudioEngine.classifySpeakerPositionRole(dx, dy)
            }
        }

        if (isSecondarySpeakerPlaying && !speakerHudDismissed && !screenOffMode && idOverlay == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF000000))
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) { speakerHudDismissed = true },
                contentAlignment = Alignment.Center
            ) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(28.dp))
                        .background(Color(0xFF000000))
                        .border(2.5.dp, DuoColors.Accent, RoundedCornerShape(28.dp))
                        .padding(horizontal = 44.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "${state.displaySlot}",
                        fontSize = 92.sp,
                        fontWeight = FontWeight.Black,
                        color = Color.White
                    )
                    Text(
                        text = resolvedSpeakerRole,
                        fontSize = 26.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = android.os.Build.MODEL ?: "Loa phụ DUO",
                        fontSize = 13.sp,
                        color = Color(0xFFB4B4BE)
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(Color(0xFF141418))
                                .border(1.dp, Color(0xFF33333D), CircleShape)
                                .duoInteractive(CircleShape) { onToggleScreenOffMode(true) }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(Icons.Rounded.Bedtime, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(13.dp))
                                Text("Tắt màn hình", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                        }
                    }
                }
            }
        }

        // Manual Screen-Off Audio Mode Pure Blackout Overlay (allows physical screen timeout while audio keeps playing)
        if (screenOffMode && idOverlay == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF000000))
                    .clickable(
                        indication = null,
                        interactionSource = remember { MutableInteractionSource() }
                    ) { onToggleScreenOffMode(false) },
                contentAlignment = Alignment.BottomCenter
            ) {
                Text(
                    text = "Chế độ tắt màn hình · Đang phát nhạc nền · Chạm để bật lại",
                    fontSize = 10.5.sp,
                    color = Color(0xFF44444C),
                    modifier = Modifier.padding(bottom = 26.dp)
                )
            }
        }

        // Windows Win+P Style 4-Mode Project Switcher Dialog
        if (showProjectDialog) {
            ProjectDialog(
                strings = strings,
                direction = projectDirectionDraft,
                activeMode = state.projectMode,
                connected = state.connected,
                onChangeDirection = { projectDirectionDraft = it },
                onSelectMode = { mode ->
                    client.requestProjectMode(mode, projectDirectionDraft)
                    if (projectDirectionDraft == "android_to_win" && mode == "second_only") {
                        showAndroidSecondOnlyConfirm = true
                    } else if (mode !in listOf("source_only", "kvm") && projectDirectionDraft == "win_to_android") {
                        tab = 1
                    }
                },
                onDismiss = { showProjectDialog = false }
            )
        }

        // Confirmation dialog before dimming Android primary screen in Second Screen Only mode
        if (showAndroidSecondOnlyConfirm) {
            Dialog(onDismissRequest = {
                showAndroidSecondOnlyConfirm = false
                client.requestProjectMode("duplicate", "android_to_win")
            }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "XÁC NHẬN CHỈ MÀN HÌNH PHỤ",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = "Màn hình phụ đã hiển thị chưa?",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                    Text(
                        text = "Để tránh tắt màn hình chính khi bên kia chưa lên hình, hãy kiểm tra xem màn hình phụ đã hiện nội dung hay chưa.",
                        fontSize = 12.5.sp,
                        color = DuoColors.InkSecondary
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) {
                                    showAndroidSecondOnlyConfirm = false
                                    client.confirmSecondOnlyBlankAndroid(false)
                                    client.requestProjectMode("duplicate", "android_to_win")
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Chưa hiện", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Accent)
                                .duoInteractive(CircleShape) {
                                    showAndroidSecondOnlyConfirm = false
                                    client.confirmSecondOnlyBlankAndroid(true)
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Đã hiện · Tắt chính", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }
        }

        // Android Host -> Secondary Client "Second screen Only" confirmation (never dims Host before confirmation!)
        pendingHostSecondOnly?.let { clientLabel ->
            Dialog(onDismissRequest = { client.confirmHostSecondOnlyBlank(false) }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Accent, RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "CHỈ MÀN HÌNH PHỤ (ANDROID HOST)",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = "Màn hình phụ $clientLabel đã hiển thị chưa?",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                    Text(
                        text = "Màn hình chính sẽ chỉ tắt tối sau khi bạn xác nhận $clientLabel đã hiện hình ổn định. Chạm bất kỳ để bật sáng lại.",
                        fontSize = 12.5.sp,
                        color = DuoColors.InkSecondary
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { client.confirmHostSecondOnlyBlank(false) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Chưa hiện", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Accent)
                                .duoInteractive(CircleShape) { client.confirmHostSecondOnlyBlank(true) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Đã hiện · Tắt chính", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }
        }

        // Smart Wake Installer Confirmation Dialog on Android (only asks if target is uninstalled or older!)
        pendingAndroidWakePrompt?.let { (hostTarget, probed) ->
            val installed = probed.first
            val remoteVer = probed.second
            val label = hostTarget.name.ifBlank { hostTarget.ip }
            Dialog(onDismissRequest = { pendingAndroidWakePrompt = null }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = if (!installed) "THIẾT BỊ CHƯA CÀI DUO" else "CẬP NHẬT PHIÊN BẢN MỚI",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = if (!installed) "Gửi file cài đặt DUO tới $label?" else "Gửi bản v${AppUpdater.CURRENT_VERSION} tới $label?",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                    Text(
                        text = if (!installed) {
                            "Thiết bị $label (${hostTarget.ip}) chưa cài DUO. Bạn có muốn gửi file cài đặt (.apk / .exe) sang máy đó không?"
                        } else {
                            "Thiết bị $label đang dùng bản ${if (remoteVer.isNotBlank()) "v$remoteVer" else "cũ"} (bản mới là v${AppUpdater.CURRENT_VERSION}). Gửi file cập nhật mới hơn?"
                        },
                        fontSize = 12.5.sp,
                        color = DuoColors.InkSecondary
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { pendingAndroidWakePrompt = null }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Không gửi", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Accent)
                                .duoInteractive(CircleShape) {
                                    pendingAndroidWakePrompt = null
                                    client.wakeWindowsHost(hostTarget, pushInstaller = true)
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("✓ Gửi file cài đặt", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }
        }

        usbConnectPrompt?.let { usbPrompt ->
            Dialog(onDismissRequest = { client.respondUsbConnectPrompt(false) }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        text = "KẾT NỐI USB / TYPE-C",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        color = DuoColors.Accent
                    )
                    Text(
                        text = "${usbPrompt.hostName} vừa cắm kết nối qua USB / Type-C. Bạn có muốn kết nối DUO không?",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = DuoColors.InkPrimary
                    )
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Canvas)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { client.respondUsbConnectPrompt(false) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Từ chối", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(DuoColors.Accent)
                                .duoInteractive(CircleShape) { client.respondUsbConnectPrompt(accepted = true, claimHost = true) }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Tôi là Host", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        }
                    }
                }
            }
        }

        if (showSendInstallerDialog) {
            SendInstallerDialog(
                client = client,
                discoveredHosts = discovered,
                btTargets = bluetoothTargets,
                sendState = installerSendState,
                onRequestBtPermission = onRequestRuntimePermissions,
                onDismiss = { showSendInstallerDialog = false }
            )
        }

        // In-app KVM cursor overlay: scaled to actual display dimensions + transparent hollow outline-only!
        val activeKvmCursor = kvmCursor
        if (activeKvmCursor != null && activeKvmCursor.visible) {
            val dm = androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics
            Canvas(modifier = Modifier.fillMaxSize()) {
                val px = activeKvmCursor.nx * size.width
                val py = activeKvmCursor.ny * size.height
                val diagIn = kotlin.math.hypot(
                    (size.width / dm.xdpi.coerceAtLeast(72f)).toDouble(),
                    (size.height / dm.ydpi.coerceAtLeast(72f)).toDouble()
                ).toFloat().coerceIn(3.5f, 16f)
                val physRatio = (diagIn / 8.5f).coerceIn(0.65f, 1.45f)
                val s = (24.dp.toPx() * physRatio * activeKvmCursor.scale.coerceIn(0.55f, 1.85f))
                    .coerceIn(18.dp.toPx(), 52.dp.toPx())
                if (activeKvmCursor.shape == "arrow") {
                    val p = Path().apply {
                        moveTo(px, py)
                        lineTo(px, py + s)
                        lineTo(px + s * 0.28f, py + s * 0.74f)
                        lineTo(px + s * 0.48f, py + s * 1.08f)
                        lineTo(px + s * 0.62f, py + s * 1.01f)
                        lineTo(px + s * 0.43f, py + s * 0.68f)
                        lineTo(px + s * 0.74f, py + s * 0.68f)
                        close()
                    }
                    drawPath(p, color = Color(0xD8000000), style = Stroke(width = 3.0.dp.toPx(), join = StrokeJoin.Round))
                    drawPath(p, color = Color.White, style = Stroke(width = 1.6.dp.toPx(), join = StrokeJoin.Round))
                } else {
                    val arm = s * 0.56f
                    val gap = 3.2.dp.toPx()
                    listOf(
                        Color(0xE0000000) to 3.2.dp.toPx(),
                        Color.White to 1.7.dp.toPx()
                    ).forEach { (col, sw) ->
                        drawLine(col, androidx.compose.ui.geometry.Offset(px - arm, py), androidx.compose.ui.geometry.Offset(px - gap, py), strokeWidth = sw)
                        drawLine(col, androidx.compose.ui.geometry.Offset(px + gap, py), androidx.compose.ui.geometry.Offset(px + arm, py), strokeWidth = sw)
                        drawLine(col, androidx.compose.ui.geometry.Offset(px, py - arm), androidx.compose.ui.geometry.Offset(px, py - gap), strokeWidth = sw)
                        drawLine(col, androidx.compose.ui.geometry.Offset(px, py + gap), androidx.compose.ui.geometry.Offset(px, py + arm), strokeWidth = sw)
                    }
                }
                drawCircle(
                    color = DuoColors.Accent,
                    radius = 2.2.dp.toPx(),
                    center = androidx.compose.ui.geometry.Offset(px, py),
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }
        }

        // First-pairing 3-second auto-closing Keyboard/D-Pad Keymap Cheat Sheet
        if (showKeymapGuide3s && onboardingDone) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                contentAlignment = Alignment.BottomCenter
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 620.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xF00B0B0B))
                        .border(1.5.dp, DuoColors.Accent, RoundedCornerShape(20.dp))
                        .duoInteractive(RoundedCornerShape(20.dp)) { client.dismissKeymapGuide3s() }
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "PHÍM BÀN PHÍM & D-PAD TRÊN MÀN PHỤ (TỰ TẮT SAU 3S)",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = DuoColors.Accent
                        )
                        Text(
                            text = "Xem lại ở (?)",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFBDBAB4)
                        )
                    }
                    Text(
                        text = "↑↓←→ D-Pad · Enter OK · Backspace Xóa ký tự · Insert Lùi (Back) · Esc Home/Tắt app · Tab/Alt+Tab Đa nhiệm · PrtSc Chụp ảnh · Home/End Media · PgUp/PgDn Chuyển/Tua · Cuộn trong Bản đồ = Zoom · Ctrl+C/X/V/Z/S/N/O/P · Win+E/I · Alt+F4 · F1–F7 Hệ thống · F8–F12 Tự học D-Pad",
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = Color.White
                    )
                }
            }
        }

        // First-launch visual quick guide (with Skip button & reopenable via ?)
        if (!onboardingDone) {
            OnboardingOverlay(
                strings = strings,
                langPref = langPref,
                customKeys = customKeyBindings,
                learningSlot = learningDpadSlot,
                onStartLearnDpad = { slot -> client.startLearnDpadKey(slot) },
                onAssignPreset = { slot, kind, action, label -> client.assignCustomKeyPreset(slot, kind, action, label) },
                onLearnKeyCode = { code -> client.consumeLearningDpadKey(code) },
                onOpenLanguagePicker = { showLangDialog = true },
                onDismiss = { client.prefsStore.markOnboardingDone() }
            )
        }

        // Fleet-Wide Language Picker Dialog
        if (showLangDialog) {
            Dialog(onDismissRequest = { showLangDialog = false }) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(22.dp))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = strings.languageTitle,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )

                    DUO_LANG_OPTIONS.forEach { opt ->
                        val selected = langPref == opt.code
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (selected) DuoColors.InkPrimary else DuoColors.Canvas)
                                .border(1.dp, if (selected) DuoColors.InkPrimary else DuoColors.Hairline, RoundedCornerShape(12.dp))
                                .duoInteractive(RoundedCornerShape(12.dp)) {
                                    client.setLanguage(opt.code, syncAllDevices = syncAllDevicesLang)
                                    showLangDialog = false
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = opt.nativeLabel,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) DuoColors.Surface else DuoColors.InkPrimary
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = opt.shortLabel,
                                    fontSize = 11.sp,
                                    color = if (selected) Color(0xFFBDBAB4) else DuoColors.InkMuted
                                )
                                if (selected) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = DuoColors.Accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .duoInteractive(RoundedCornerShape(12.dp)) { syncAllDevicesLang = !syncAllDevicesLang }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = syncAllDevicesLang,
                            onCheckedChange = { syncAllDevicesLang = it },
                            colors = CheckboxDefaults.colors(checkedColor = DuoColors.Accent)
                        )
                        Text(
                            text = strings.syncAllDevices,
                            fontSize = 12.sp,
                            color = DuoColors.InkSecondary
                        )
                    }
                }
            }
        }
    }
}
