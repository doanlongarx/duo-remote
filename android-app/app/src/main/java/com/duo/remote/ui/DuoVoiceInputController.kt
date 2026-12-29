package com.duo.remote.ui

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.duo.remote.core.DuoLogger
import java.util.Locale

/**
 * Pure, unit-testable helper utilities for DUO Virtual Keyboard Voice-to-Text (Speech-to-Text).
 */
object DuoVoiceInputHelper {
    private val multiWhitespaceRegex = Regex("\\s+")
    private const val NO_LEADING_SPACE_CHARS = ".,!?;:)]}%”’\"'"

    fun resolveDefaultVoiceLocale(
        appLangPref: String,
        systemLocale: Locale = Locale.getDefault()
    ): String {
        val code = if (appLangPref == "auto" || appLangPref.isBlank()) {
            val sys = systemLocale.language.lowercase(Locale.ROOT)
            when {
                sys.startsWith("vi") -> "vi"
                sys.startsWith("zh") -> "zh"
                sys.startsWith("ja") -> "ja"
                sys.startsWith("ko") -> "ko"
                else -> "en"
            }
        } else {
            appLangPref.lowercase(Locale.ROOT)
        }
        return when (code) {
            "vi" -> "vi-VN"
            "zh" -> "zh-CN"
            "ja" -> "ja-JP"
            "ko" -> "ko-KR"
            else -> "en-US"
        }
    }

    fun toggleVoiceLocale(current: String): String {
        return if (current.lowercase(Locale.ROOT).startsWith("vi")) "en-US" else "vi-VN"
    }

    fun shortLocaleLabel(localeTag: String): String {
        val lower = localeTag.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("vi") -> "VI"
            lower.startsWith("en") -> "EN"
            lower.startsWith("zh") -> "ZH"
            lower.startsWith("ja") -> "JA"
            lower.startsWith("ko") -> "KO"
            else -> localeTag.take(2).uppercase(Locale.ROOT).ifBlank { "VI" }
        }
    }

    fun formatRecognizedText(raw: String, prependSpace: Boolean): String {
        val cleaned = raw
            .replace('\r', ' ')
            .replace('\n', ' ')
            .replace(multiWhitespaceRegex, " ")
            .trim()
        if (cleaned.isEmpty()) return ""
        val first = cleaned[0]
        return if (prependSpace && first !in NO_LEADING_SPACE_CHARS) " $cleaned" else cleaned
    }

    fun isGoogleSpeechPackage(pkg: String): Boolean =
        pkg == "com.google.android.tts" ||
            pkg == "com.google.android.as" ||
            pkg == "com.google.android.googlequicksearchbox" ||
            pkg.startsWith("com.google.")

    /**
     * Prioritizes discovered Android [RecognitionService] components so Google Speech Services
     * (best Vietnamese & multilingual accuracy) are attempted ahead of single-language vendor stubs.
     */
    fun orderRecognitionServices(services: List<Pair<String, String>>): List<Pair<String, String>> {
        fun rank(pkg: String): Int = when {
            pkg == "com.google.android.tts" -> 0
            pkg == "com.google.android.as" -> 1
            pkg == "com.google.android.googlequicksearchbox" -> 2
            pkg.startsWith("com.google.") -> 3
            pkg.startsWith("com.samsung.") -> 4
            else -> 10
        }
        return services
            .distinctBy { "${it.first}/${it.second}" }
            .sortedWith(compareBy<Pair<String, String>> { rank(it.first) }.thenBy { it.first })
    }

    /**
     * Returns true when a SpeechRecognizer error indicates a service/binding/language/offline failure
     * that should fail over to the next candidate engine or the system Speech Activity.
     */
    fun shouldFailoverEngine(errorCode: Int, hasAudioPermission: Boolean): Boolean = when (errorCode) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT, // 1
        SpeechRecognizer.ERROR_NETWORK,         // 2
        SpeechRecognizer.ERROR_SERVER,          // 4
        SpeechRecognizer.ERROR_CLIENT,          // 5
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY, // 8
        11, // ERROR_SERVER_DISCONNECTED (API 31+)
        12, // ERROR_LANGUAGE_NOT_SUPPORTED (API 31+)
        13, // ERROR_LANGUAGE_UNAVAILABLE (API 31+)
        14, // ERROR_CANNOT_CHECK_SUPPORT (API 33+)
        15  // ERROR_CANNOT_LISTEN_TO_DOWNLOAD_EVENTS (API 34+)
        -> true
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> hasAudioPermission
        else -> false
    }

    fun mapSpeechErrorToVietnamese(errorCode: Int): String = when (errorCode) {
        SpeechRecognizer.ERROR_NO_MATCH -> "Không nghe rõ, bấm micro để nói lại"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Chưa nghe thấy giọng nói"
        SpeechRecognizer.ERROR_AUDIO -> "Không thu được micro trên thiết bị"
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Cần kết nối mạng để nhận dạng giọng nói"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Cần cấp quyền Micro để nhập giọng nói"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Dịch vụ giọng nói đang bận, thử lại"
        12, 13 -> "Chưa hỗ trợ gói ngôn ngữ giọng nói này"
        else -> "Không thể nhận dạng giọng nói (mã $errorCode)"
    }
}

private sealed class VoiceEngineCandidate {
    data object SystemDefault : VoiceEngineCandidate()
    data class ExplicitService(val component: ComponentName) : VoiceEngineCandidate()
    data object OnDevice : VoiceEngineCandidate()
    data object SystemActivity : VoiceEngineCandidate()
}

class DuoVoiceInputState(
    initialLocale: String,
    private val context: Context,
    private val requestPermission: () -> Unit,
    private val launchSystemSpeechActivity: (Intent) -> Boolean,
    private val onCommitText: (String) -> Unit,
    private val onWindowsFallback: () -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = context.applicationContext.getSharedPreferences("duo_ui_prefs", Context.MODE_PRIVATE)

    var localeTag by mutableStateOf(initialLocale)
        private set
    var isListening by mutableStateOf(false)
        private set
    var isProcessing by mutableStateOf(false)
        private set
    var partialText by mutableStateOf("")
        private set
    var statusMessage by mutableStateOf("")
        private set
    var statusIsSuccess by mutableStateOf(false)
        private set
    var rmsDb by mutableFloatStateOf(0f)
        private set

    private var recognizer: SpeechRecognizer? = null
    private var candidates: List<VoiceEngineCandidate> = emptyList()
    private var candidateIndex: Int = 0
    private var sessionId: Int = 0
    private var pendingStartAfterPermission: Boolean = false
    private var userRequestedStop: Boolean = false
    private var lastCommittedWasVoice: Boolean = false
    private var statusClearRunnable: Runnable? = null
    private var stopFallbackRunnable: Runnable? = null

    val shortLangLabel: String
        get() = DuoVoiceInputHelper.shortLocaleLabel(localeTag)

    fun notifyNonVoiceInput() {
        lastCommittedWasVoice = false
        if (isListening || isProcessing) {
            cancel()
        }
    }

    /**
     * If user taps Enter while speech recognition still has live partial words,
     * commits those words immediately before Enter is dispatched so nothing is lost.
     */
    fun flushPartialAndStop() {
        val pending = partialText.trim()
        cancel()
        if (pending.isNotEmpty()) {
            commitTranscript(pending)
        }
        lastCommittedWasVoice = false
    }

    fun setLocale(newLocale: String, restartIfListening: Boolean = true) {
        if (localeTag == newLocale) return
        localeTag = newLocale
        prefs.edit().putString("voice_stt_locale", newLocale).apply()
        if (restartIfListening && (isListening || isProcessing)) {
            cancel()
            start()
        } else {
            showStatus(
                "Giọng nói: ${if (newLocale.startsWith("vi")) "Tiếng Việt (VI)" else "English (EN)"}",
                success = false,
                durationMs = 1800L
            )
        }
    }

    fun toggleLocale() {
        setLocale(DuoVoiceInputHelper.toggleVoiceLocale(localeTag), restartIfListening = true)
    }

    fun toggleListening() {
        if (isListening) {
            stopAndCommit()
        } else if (isProcessing) {
            cancel()
        } else {
            start()
        }
    }

    fun dismissStatus() {
        clearStatus()
    }

    fun start() {
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            pendingStartAfterPermission = true
            requestPermission()
            return
        }
        startInternal()
    }

    fun onPermissionResult(granted: Boolean) {
        val shouldStart = pendingStartAfterPermission
        pendingStartAfterPermission = false
        if (granted && shouldStart) {
            startInternal()
        } else if (!granted) {
            showStatus("Cần cấp quyền Micro để nhập giọng nói", success = false, durationMs = 3000L)
        }
    }

    fun stopAndCommit() {
        if (!isListening) return
        userRequestedStop = true
        isListening = false
        isProcessing = true
        val activeSession = sessionId
        val capturedPartial = partialText.trim()
        runCatching { recognizer?.stopListening() }
        // Safety net: some OEM recognizers drop onResults() after manual stopListening() — commit partialText if so!
        cancelStopFallback()
        val r = Runnable {
            if (sessionId == activeSession && isProcessing) {
                destroyRecognizer()
                isProcessing = false
                if (capturedPartial.isNotEmpty()) {
                    commitTranscript(capturedPartial)
                } else {
                    showStatus("Chưa nghe thấy giọng nói", success = false, durationMs = 2000L)
                }
            }
        }
        stopFallbackRunnable = r
        mainHandler.postDelayed(r, 1100L)
    }

    fun cancel() {
        sessionId++
        userRequestedStop = false
        cancelStopFallback()
        destroyRecognizer()
        isListening = false
        isProcessing = false
        partialText = ""
        rmsDb = 0f
    }

    fun onSystemActivityResult(resultCode: Int, data: Intent?) {
        isListening = false
        isProcessing = false
        partialText = ""
        rmsDb = 0f
        if (resultCode != Activity.RESULT_OK || data == null) return
        val results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        val best = results?.firstOrNull { it.isNotBlank() }.orEmpty()
        if (best.isNotBlank()) {
            commitTranscript(best)
        }
    }

    fun dispose() {
        sessionId++
        cancelStopFallback()
        statusClearRunnable?.let { mainHandler.removeCallbacks(it) }
        statusClearRunnable = null
        destroyRecognizer()
    }

    private fun startInternal() {
        cancel()
        clearStatus()
        candidates = discoverCandidates()
        candidateIndex = 0
        if (candidates.isEmpty()) {
            DuoLogger.warn("voice-kb", "No Android SpeechRecognizer or RECOGNIZE_SPEECH activity found; falling back to Win+H")
            onWindowsFallback()
            showStatus("Chưa có dịch vụ giọng nói Android · Đã bật Win+H trên PC", success = false, durationMs = 3600L)
            return
        }
        tryNextCandidate()
    }

    private fun discoverCandidates(): List<VoiceEngineCandidate> {
        val list = mutableListOf<VoiceEngineCandidate>()
        val pm = context.packageManager

        val discoveredServices = runCatching {
            val intent = Intent(RecognitionService.SERVICE_INTERFACE)
            @Suppress("DEPRECATION")
            val infos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                pm.queryIntentServices(intent, 0)
            }
            infos.mapNotNull { ri ->
                val si = ri.serviceInfo ?: return@mapNotNull null
                if (!si.exported) return@mapNotNull null
                si.packageName to si.name
            }
        }.getOrDefault(emptyList())

        val ordered = DuoVoiceInputHelper.orderRecognitionServices(discoveredServices)
        val defaultAvailable = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
        val currentDefaultSvc = runCatching {
            Settings.Secure.getString(context.contentResolver, "voice_recognition_service").orEmpty()
        }.getOrDefault("")
        val firstGoogle = ordered.firstOrNull { DuoVoiceInputHelper.isGoogleSpeechPackage(it.first) }
        val preferGoogleFirst = localeTag.startsWith("vi") &&
            firstGoogle != null &&
            currentDefaultSvc.isNotBlank() &&
            !DuoVoiceInputHelper.isGoogleSpeechPackage(currentDefaultSvc.substringBefore('/'))

        if (preferGoogleFirst) {
            firstGoogle?.let {
                list.add(VoiceEngineCandidate.ExplicitService(ComponentName(it.first, it.second)))
            }
        }
        if (defaultAvailable) {
            list.add(VoiceEngineCandidate.SystemDefault)
        }
        ordered.take(3).forEach { (pkg, cls) ->
            val cn = ComponentName(pkg, cls)
            val already = list.any { it is VoiceEngineCandidate.ExplicitService && it.component == cn }
            if (!already) {
                list.add(VoiceEngineCandidate.ExplicitService(cn))
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)
        ) {
            list.add(VoiceEngineCandidate.OnDevice)
        }

        val actIntent = buildRecognizerIntent(forActivity = true)
        val hasActivity = runCatching { actIntent.resolveActivity(pm) != null }.getOrDefault(false)
        if (hasActivity) {
            list.add(VoiceEngineCandidate.SystemActivity)
        }
        return list
    }

    private fun tryNextCandidate() {
        while (candidateIndex < candidates.size) {
            val cand = candidates[candidateIndex++]
            when (cand) {
                is VoiceEngineCandidate.SystemActivity -> {
                    destroyRecognizer()
                    isListening = false
                    isProcessing = true
                    partialText = ""
                    val launched = launchSystemSpeechActivity(buildRecognizerIntent(forActivity = true))
                    if (launched) {
                        DuoLogger.info("voice-kb", "Launched system ACTION_RECOGNIZE_SPEECH activity (locale=$localeTag)")
                        return
                    }
                    isProcessing = false
                }
                else -> {
                    if (startInlineRecognizer(cand)) return
                }
            }
        }
        destroyRecognizer()
        isListening = false
        isProcessing = false
        onWindowsFallback()
        showStatus("Không gọi được giọng nói Android · Đã bật Win+H trên PC", success = false, durationMs = 3400L)
    }

    private fun startInlineRecognizer(candidate: VoiceEngineCandidate): Boolean {
        destroyRecognizer()
        val sr = runCatching {
            when (candidate) {
                is VoiceEngineCandidate.SystemDefault -> SpeechRecognizer.createSpeechRecognizer(context)
                is VoiceEngineCandidate.ExplicitService -> SpeechRecognizer.createSpeechRecognizer(context, candidate.component)
                is VoiceEngineCandidate.OnDevice -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                    } else null
                }
                is VoiceEngineCandidate.SystemActivity -> null
            }
        }.onFailure { e ->
            DuoLogger.warn("voice-kb", "createSpeechRecognizer failed for $candidate: ${e.message}")
        }.getOrNull() ?: return false

        val activeSession = ++sessionId
        userRequestedStop = false
        partialText = ""
        rmsDb = 0f
        recognizer = sr

        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (sessionId != activeSession) return
                isListening = true
                isProcessing = false
            }

            override fun onBeginningOfSpeech() {
                if (sessionId != activeSession) return
                isListening = true
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (sessionId != activeSession) return
                rmsDb = rmsdB.coerceIn(0f, 12f)
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (sessionId != activeSession) return
                isListening = false
                isProcessing = true
            }

            override fun onError(error: Int) {
                if (sessionId != activeSession) return
                cancelStopFallback()
                val capturedPartial = partialText.trim()
                destroyRecognizer()
                isListening = false
                isProcessing = false
                rmsDb = 0f
                DuoLogger.warn("voice-kb", "SpeechRecognizer error=$error on $candidate (partial='${capturedPartial.take(40)}')")

                if (capturedPartial.isNotEmpty() &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || userRequestedStop)
                ) {
                    commitTranscript(capturedPartial)
                    return
                }

                val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                    PackageManager.PERMISSION_GRANTED
                if (DuoVoiceInputHelper.shouldFailoverEngine(error, hasPerm) && candidateIndex < candidates.size) {
                    tryNextCandidate()
                    return
                }
                showStatus(DuoVoiceInputHelper.mapSpeechErrorToVietnamese(error), success = false, durationMs = 2600L)
            }

            override fun onResults(results: Bundle?) {
                if (sessionId != activeSession) return
                cancelStopFallback()
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val best = matches?.firstOrNull { it.isNotBlank() } ?: partialText
                destroyRecognizer()
                isListening = false
                isProcessing = false
                partialText = ""
                rmsDb = 0f
                if (best.isNotBlank()) {
                    commitTranscript(best)
                } else {
                    showStatus("Không nghe rõ, bấm micro để nói lại", success = false, durationMs = 2200L)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (sessionId != activeSession) return
                val part = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull { it.isNotBlank() }
                    .orEmpty()
                if (part.isNotBlank()) {
                    partialText = part
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        return runCatching {
            val intent = buildRecognizerIntent(forActivity = false)
            sr.startListening(intent)
            isListening = true
            isProcessing = false
            DuoLogger.info("voice-kb", "Started inline speech recognition via $candidate (locale=$localeTag)")
            true
        }.onFailure { e ->
            DuoLogger.warn("voice-kb", "startListening failed on $candidate: ${e.message}")
            destroyRecognizer()
        }.getOrDefault(false)
    }

    private fun buildRecognizerIntent(forActivity: Boolean): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, localeTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, localeTag)
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            if (forActivity) {
                putExtra(
                    RecognizerIntent.EXTRA_PROMPT,
                    if (localeTag.startsWith("vi")) "Nói tiếng Việt để nhập vào Windows..."
                    else "Speak to type into Windows..."
                )
            } else {
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            }
        }

    private fun commitTranscript(rawText: String) {
        val formatted = DuoVoiceInputHelper.formatRecognizedText(rawText, prependSpace = lastCommittedWasVoice)
        if (formatted.isEmpty()) return
        lastCommittedWasVoice = true
        onCommitText(formatted)
        val preview = formatted.trim().let { if (it.length > 36) "${it.take(36)}…" else it }
        showStatus("✓ $preview", success = true, durationMs = 2000L)
    }

    private fun destroyRecognizer() {
        val old = recognizer
        recognizer = null
        if (old != null) {
            runCatching { old.cancel() }
            runCatching { old.destroy() }
        }
    }

    private fun cancelStopFallback() {
        stopFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
        stopFallbackRunnable = null
    }

    private fun clearStatus() {
        statusClearRunnable?.let { mainHandler.removeCallbacks(it) }
        statusClearRunnable = null
        statusMessage = ""
        statusIsSuccess = false
    }

    private fun showStatus(msg: String, success: Boolean, durationMs: Long) {
        statusClearRunnable?.let { mainHandler.removeCallbacks(it) }
        statusMessage = msg
        statusIsSuccess = success
        val r = Runnable {
            statusMessage = ""
            statusIsSuccess = false
        }
        statusClearRunnable = r
        mainHandler.postDelayed(r, durationMs)
    }
}

@Composable
fun rememberDuoVoiceInputState(
    onCommitText: (String) -> Unit,
    onWindowsFallback: () -> Unit
): DuoVoiceInputState {
    val context = LocalContext.current
    val latestCommit by rememberUpdatedState(onCommitText)
    val latestFallback by rememberUpdatedState(onWindowsFallback)

    val stateRef = remember { arrayOfNulls<DuoVoiceInputState>(1) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        stateRef[0]?.onPermissionResult(granted)
    }

    val speechActivityLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        stateRef[0]?.onSystemActivityResult(result.resultCode, result.data)
    }

    val initialLocale = remember(context) {
        val prefs = context.applicationContext.getSharedPreferences("duo_ui_prefs", Context.MODE_PRIVATE)
        val saved = prefs.getString("voice_stt_locale", null)
        if (!saved.isNullOrBlank()) {
            saved
        } else {
            val appLang = prefs.getString("lang_pref", "auto") ?: "auto"
            DuoVoiceInputHelper.resolveDefaultVoiceLocale(appLang, Locale.getDefault())
        }
    }

    val state = remember(context) {
        DuoVoiceInputState(
            initialLocale = initialLocale,
            context = context,
            requestPermission = { permissionLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            launchSystemSpeechActivity = { intent ->
                runCatching {
                    speechActivityLauncher.launch(intent)
                    true
                }.onFailure { e ->
                    DuoLogger.warn("voice-kb", "launchSystemSpeechActivity failed: ${e.message}")
                }.getOrDefault(false)
            },
            onCommitText = { text -> latestCommit(text) },
            onWindowsFallback = { latestFallback() }
        )
    }
    stateRef[0] = state

    DisposableEffect(state) {
        onDispose { state.dispose() }
    }

    return state
}
