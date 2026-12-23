package com.duo.remote.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Login
import androidx.compose.material.icons.filled.Logout
import androidx.compose.material.icons.filled.MergeType
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoLogEntry
import com.duo.remote.core.DuoLogExporter
import com.duo.remote.core.DuoLogger
import com.duo.remote.core.DuoProtocol
import com.duo.remote.core.DuoTgPhoneStage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogsScreen(
    strings: DuoAndroidStrings,
    entries: List<DuoLogEntry>,
    logExporter: DuoLogExporter,
    windowsHostIp: String?,
    windowsPort: Int = DuoProtocol.HUB_PORT
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tgState by logExporter.telegramState.collectAsState()

    var selectedCategory by remember { mutableStateOf("all") }
    var errorsOnly by remember { mutableStateOf(false) }
    var copiedBanner by remember { mutableStateOf(false) }

    var sendingAg by remember { mutableStateOf(false) }
    var sendingTg by remember { mutableStateOf(false) }
    var mergingLogs by remember { mutableStateOf(false) }
    var feedbackBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    // Telegram Login Dialog state (Default: Phone + OTP + 2FA via TDLib like Hires-DAC!)
    var showTgDialog by remember { mutableStateOf(false) }
    val tgPhoneState by logExporter.phoneClient.state.collectAsState()
    var tgPhoneMode by remember { mutableStateOf(true) }
    var tgPhoneInput by remember { mutableStateOf("") }
    var tgOtpInput by remember { mutableStateOf("") }
    var tgPasswordInput by remember { mutableStateOf("") }
    var tgBotTokenInput by remember { mutableStateOf("") }
    var tgChatIdInput by remember { mutableStateOf(tgState.chatId) }
    var tgLoginBusy by remember { mutableStateOf(false) }
    var tgLoginStatus by remember { mutableStateOf("") }
    var tgDeepLink by remember { mutableStateOf("") }
    var pendingSendAfterLogin by remember { mutableStateOf(false) }
    var pollJob by remember { mutableStateOf<Job?>(null) }

    val timeFmt = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.US) }
    val filtered = remember(entries, selectedCategory, errorsOnly) {
        entries.asReversed().filter { e ->
            (selectedCategory == "all" || e.category == selectedCategory) &&
                (!errorsOnly || e.level == "error" || e.level == "warn")
        }
    }

    val categories = listOf(
        "all" to "All",
        "audio" to "Audio",
        "video" to "Video",
        "control" to "Control",
        "project" to "Project",
        "files" to "Files",
        "network" to "Network",
        "system" to "System"
    )

    fun triggerSendTelegram() {
        if (sendingTg) return
        sendingTg = true
        feedbackBanner = true to "Đang tạo file .txt và gửi qua Telegram..."
        scope.launch {
            val targetEntries = if (selectedCategory == "all" && !errorsOnly) entries else filtered.asReversed()
            val res = logExporter.sendLogsTxtToTelegram(targetEntries, windowsHostIp, windowsPort)
            sendingTg = false
            if (res.needsLogin) {
                pendingSendAfterLogin = true
                tgLoginStatus = ""
                showTgDialog = true
                feedbackBanner = false to "Vui lòng đăng nhập Telegram để gửi file .txt."
            } else if (res.ok) {
                feedbackBanner = true to res.message
            } else {
                feedbackBanner = false to res.error
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            EditorialKicker("LIVE DIAGNOSTICS · :19843/API/LOGS")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${strings.navLogs} (${filtered.size})",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary,
                    maxLines = 1,
                    softWrap = false
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) {
                                val text = filtered.take(150).joinToString("\n") { e ->
                                    "[${timeFmt.format(Date(e.ts))}] [${e.level.uppercase()}] [${e.category}] ${e.message}${if (e.detail.isNotBlank()) " | ${e.detail}" else ""}"
                                }
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("DUO Logs", text))
                                copiedBanner = true
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, tint = DuoColors.InkPrimary, modifier = Modifier.size(12.dp))
                        Text(if (copiedBanner) "Copied" else "Copy", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(DuoColors.Surface)
                            .border(1.dp, DuoColors.Hairline, CircleShape)
                            .duoInteractive(CircleShape) {
                                DuoLogger.clear()
                                copiedBanner = false
                                feedbackBanner = null
                            }
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, tint = DuoColors.InkPrimary, modifier = Modifier.size(13.dp))
                        Text("Clear", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                }
            }
        }

        // Primary Action Bar: Send to Antigravity + Send Telegram (.txt) + Telegram Login
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 1. Send Straight to Antigravity
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Accent)
                    .duoInteractive(CircleShape) {
                        if (sendingAg) return@duoInteractive
                        sendingAg = true
                        feedbackBanner = true to "Đang gửi nhật ký thẳng tới Antigravity..."
                        scope.launch {
                            val targetEntries = if (selectedCategory == "all" && !errorsOnly) entries else filtered.asReversed()
                            val res = logExporter.sendToAntigravity(targetEntries, windowsHostIp, windowsPort, true)
                            sendingAg = false
                            feedbackBanner = if (res.ok) true to res.message else false to res.error
                        }
                    }
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = DuoColors.OnAccent, modifier = Modifier.size(14.dp))
                Text(
                    text = if (sendingAg) "Đang gửi..." else "Gửi thẳng Antigravity",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.OnAccent
                )
            }

            // 2. Merge ALL Connected Devices Logs -> Single .txt -> Notify & Send Telegram
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xFF2AABEE))
                    .duoInteractive(CircleShape) {
                        if (mergingLogs) return@duoInteractive
                        mergingLogs = true
                        feedbackBanner = true to "Đang gộp Log từ toàn bộ thiết bị cùng kết nối..."
                        scope.launch {
                            val res = logExporter.mergeFleetLogsAndSendToTelegram(
                                entries = entries,
                                windowsHostIp = windowsHostIp,
                                windowsPort = windowsPort,
                                onProgress = { msg -> feedbackBanner = true to msg }
                            )
                            mergingLogs = false
                            if (res.ok) {
                                feedbackBanner = true to res.message
                            } else if (res.needsLogin) {
                                feedbackBanner = false to res.error
                                pendingSendAfterLogin = true
                                showTgDialog = true
                            } else {
                                feedbackBanner = false to res.error
                            }
                        }
                    }
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.MergeType, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                Text(
                    text = if (mergingLogs) "Đang gộp..." else "Gộp Log",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }

            // 3. Send Telegram (.txt)
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.InkPrimary)
                    .duoInteractive(CircleShape) { triggerSendTelegram() }
                    .padding(horizontal = 13.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.Send, contentDescription = null, tint = DuoColors.OnInkPrimary, modifier = Modifier.size(13.dp))
                Text(
                    text = if (sendingTg) "Đang gửi .txt..." else "Gửi Telegram (.txt)",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.OnInkPrimary
                )
            }

            // 3. Telegram Login / Account Status Pill
            val tgAccountLabel = if (tgState.loggedIn) {
                if (tgState.userName.isNotBlank()) "@${tgState.userName}" else tgState.firstName.ifBlank { tgState.chatId }
            } else {
                "Đăng nhập Telegram"
            }
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(DuoColors.Surface)
                    .border(
                        1.dp,
                        if (tgState.loggedIn) Color(0xFF2AABEE) else DuoColors.Hairline,
                        CircleShape
                    )
                    .duoInteractive(CircleShape) {
                        pendingSendAfterLogin = false
                        tgLoginStatus = ""
                        tgChatIdInput = tgState.chatId
                        showTgDialog = true
                    }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(
                    Icons.Default.Login,
                    contentDescription = null,
                    tint = if (tgState.loggedIn) Color(0xFF2AABEE) else DuoColors.InkPrimary,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = tgAccountLabel,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkPrimary
                )
            }
        }

        // Status Feedback Banner
        feedbackBanner?.let { (isOk, msg) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (isOk) Color(0x1F2EA043) else Color(0x24D95D24))
                    .border(
                        1.dp,
                        if (isOk) Color(0x552EA043) else Color(0x66D95D24),
                        RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = msg,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = DuoColors.InkPrimary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "✕",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkMuted,
                    modifier = Modifier
                        .duoInteractive(CircleShape) { feedbackBanner = null }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            LogFilterChip("Warn/Err", errorsOnly) { errorsOnly = !errorsOnly }
            categories.forEach { (id, label) ->
                LogFilterChip(label, selectedCategory == id) { selectedCategory = id }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF101010))
                .border(1.dp, Color(0xFF262626), RoundedCornerShape(18.dp))
                .padding(12.dp)
        ) {
            if (filtered.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("No logs in this filter yet.", color = Color(0xFF8A8782), fontSize = 12.sp)
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(filtered, key = { it.id }) { e ->
                        val lvlColor = when (e.level) {
                            "error" -> Color(0xFFFF6B57)
                            "warn" -> Color(0xFFFFB74D)
                            else -> Color(0xFF6DD47E)
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF181818))
                                .padding(horizontal = 10.dp, vertical = 7.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = e.level.uppercase(),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = lvlColor,
                                        fontFamily = FontFamily.Monospace
                                    )
                                    Text(
                                        text = "[${e.category}]",
                                        fontSize = 10.sp,
                                        color = DuoColors.Accent,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                                Text(
                                    text = timeFmt.format(Date(e.ts)),
                                    fontSize = 9.5.sp,
                                    color = Color(0xFF8C8983),
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = e.message,
                                fontSize = 11.5.sp,
                                color = Color(0xFFF2EFEA),
                                fontFamily = FontFamily.Monospace
                            )
                            if (e.detail.isNotBlank()) {
                                Text(
                                    text = e.detail,
                                    fontSize = 10.sp,
                                    color = Color(0xFFA09C95),
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Telegram Login Modal Dialog
    if (showTgDialog) {
        AlertDialog(
            onDismissRequest = {
                pollJob?.cancel()
                pollJob = null
                showTgDialog = false
            },
            containerColor = DuoColors.Canvas,
            title = {
                Text(
                    text = "Đăng nhập Telegram (Gửi file .txt)",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (tgState.loggedIn) {
                        val userDisp = if (tgState.userName.isNotBlank()) "@${tgState.userName}" else tgState.firstName
                        Text(
                            text = "✓ Đã đăng nhập: $userDisp\nBot: @${tgState.botUsername} · Chat ID: ${tgState.chatId}",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = DuoColors.InkPrimary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(CircleShape)
                                    .background(DuoColors.Accent)
                                    .duoInteractive(CircleShape) {
                                        showTgDialog = false
                                        triggerSendTelegram()
                                    }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("Gửi file .txt ngay", color = DuoColors.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            Row(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(DuoColors.Surface)
                                    .border(1.dp, DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        logExporter.logoutTelegram()
                                        tgLoginStatus = "Đã đăng xuất Telegram."
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Default.Logout, contentDescription = null, modifier = Modifier.size(13.dp))
                                Text("Đăng xuất", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        // Mode switcher: Phone (TDLib, default like Hires-DAC) vs Bot Token
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LogFilterChip("Số điện thoại (Hires-DAC)", tgPhoneMode) {
                                tgPhoneMode = true
                                tgLoginStatus = ""
                            }
                            LogFilterChip("Bot Token", !tgPhoneMode) {
                                tgPhoneMode = false
                                tgLoginStatus = ""
                            }
                        }

                        if (tgPhoneMode) {
                            if (tgPhoneState.stage == DuoTgPhoneStage.READY) {
                                Text(
                                    text = "Đã đăng nhập Telegram: ${if (tgPhoneState.username.isNotBlank()) "@${tgPhoneState.username}" else tgPhoneState.displayName} (Saved Messages)",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = DuoColors.Accent
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(CircleShape)
                                        .background(DuoColors.InkPrimary)
                                        .duoInteractive(CircleShape) {
                                            showTgDialog = false
                                            triggerSendTelegram()
                                        }
                                        .padding(vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Gửi .txt vào Saved Messages", color = DuoColors.OnInkPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(CircleShape)
                                        .background(DuoColors.Surface)
                                        .border(1.dp, DuoColors.Hairline, CircleShape)
                                        .duoInteractive(CircleShape) {
                                            scope.launch {
                                                logExporter.phoneClient.logout()
                                                tgLoginStatus = "Đã đăng xuất Telegram."
                                            }
                                        }
                                        .padding(vertical = 9.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text("Đăng xuất", color = DuoColors.InkPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                                }
                            } else {
                                Text(
                                    text = "Đăng nhập qua số điện thoại Telegram (dùng chung API Hires-DAC). File .txt sẽ gửi thẳng vào Saved Messages.",
                                    fontSize = 11.5.sp,
                                    color = DuoColors.InkSecondary
                                )
                                when (tgPhoneState.stage) {
                                    DuoTgPhoneStage.WAIT_CODE -> {
                                        OutlinedTextField(
                                            value = tgOtpInput,
                                            onValueChange = { tgOtpInput = it },
                                            label = { Text("Mã OTP từ Telegram", fontSize = 11.sp) },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(CircleShape)
                                                .background(DuoColors.Accent)
                                                .duoInteractive(CircleShape) {
                                                    if (tgLoginBusy || tgOtpInput.isBlank()) return@duoInteractive
                                                    tgLoginBusy = true
                                                    scope.launch {
                                                        val (ok, msg) = logExporter.phoneClient.submitCode(tgOtpInput)
                                                        tgLoginBusy = false
                                                        tgLoginStatus = msg
                                                        if (ok && pendingSendAfterLogin) {
                                                            delay(1200L)
                                                            if (logExporter.phoneClient.state.value.stage == DuoTgPhoneStage.READY) {
                                                                pendingSendAfterLogin = false
                                                                showTgDialog = false
                                                                triggerSendTelegram()
                                                            }
                                                        }
                                                    }
                                                }
                                                .padding(vertical = 10.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(if (tgLoginBusy) "Đang xác thực..." else "Xác nhận OTP", color = DuoColors.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    DuoTgPhoneStage.WAIT_PASSWORD -> {
                                        OutlinedTextField(
                                            value = tgPasswordInput,
                                            onValueChange = { tgPasswordInput = it },
                                            label = {
                                                Text(
                                                    if (tgPhoneState.passwordHint.isNotBlank()) "Mật khẩu 2FA (${tgPhoneState.passwordHint})"
                                                    else "Mật khẩu 2FA Telegram",
                                                    fontSize = 11.sp
                                                )
                                            },
                                            singleLine = true,
                                            visualTransformation = PasswordVisualTransformation(),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(CircleShape)
                                                .background(DuoColors.Accent)
                                                .duoInteractive(CircleShape) {
                                                    if (tgLoginBusy || tgPasswordInput.isBlank()) return@duoInteractive
                                                    tgLoginBusy = true
                                                    scope.launch {
                                                        val (ok, msg) = logExporter.phoneClient.submitPassword(tgPasswordInput)
                                                        tgLoginBusy = false
                                                        tgLoginStatus = msg
                                                        if (ok && pendingSendAfterLogin) {
                                                            delay(1200L)
                                                            if (logExporter.phoneClient.state.value.stage == DuoTgPhoneStage.READY) {
                                                                pendingSendAfterLogin = false
                                                                showTgDialog = false
                                                                triggerSendTelegram()
                                                            }
                                                        }
                                                    }
                                                }
                                                .padding(vertical = 10.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(if (tgLoginBusy) "Đang kiểm tra..." else "Xác nhận 2FA", color = DuoColors.OnAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    else -> {
                                        OutlinedTextField(
                                            value = tgPhoneInput,
                                            onValueChange = { tgPhoneInput = it },
                                            label = { Text("+84912345678 hoặc 0912345678", fontSize = 11.sp) },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(CircleShape)
                                                .background(DuoColors.InkPrimary)
                                                .duoInteractive(CircleShape) {
                                                    if (tgLoginBusy || tgPhoneInput.isBlank()) return@duoInteractive
                                                    tgLoginBusy = true
                                                    tgLoginStatus = "Đang khởi tạo TDLib & gửi OTP..."
                                                    scope.launch {
                                                        val (_, msg) = logExporter.phoneClient.sendPhoneNumber(tgPhoneInput)
                                                        tgLoginBusy = false
                                                        tgLoginStatus = msg
                                                    }
                                                }
                                                .padding(vertical = 10.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(if (tgLoginBusy) "Đang gửi OTP..." else "Gửi mã OTP Telegram", color = DuoColors.OnInkPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        } else {
                        Text(
                            text = "Nhập Telegram Bot Token (tạo tại @BotFather) rồi bấm Mở Telegram để đăng nhập 1 chạm, hoặc nhập thẳng Chat ID.",
                            fontSize = 11.5.sp,
                            color = DuoColors.InkSecondary
                        )
                        OutlinedTextField(
                            value = tgBotTokenInput,
                            onValueChange = { tgBotTokenInput = it },
                            label = {
                                Text(
                                    if (tgState.hasBotToken) "Bot Token (đã lưu — bỏ trống để dùng lại)"
                                    else "Telegram Bot Token",
                                    fontSize = 11.sp
                                )
                            },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(CircleShape)
                                .background(DuoColors.InkPrimary)
                                .duoInteractive(CircleShape) {
                                    if (tgLoginBusy) return@duoInteractive
                                    pollJob?.cancel()
                                    tgLoginBusy = true
                                    tgLoginStatus = "Đang kiểm tra Bot Token..."
                                    scope.launch {
                                        val res = logExporter.startTelegramLogin(tgBotTokenInput)
                                        tgLoginBusy = false
                                        if (!res.ok) {
                                            tgLoginStatus = res.error
                                            return@launch
                                        }
                                        tgDeepLink = res.deepLink
                                        tgLoginStatus = "Đang mở Telegram (@${res.botUsername})... Bấm START trong Telegram để hoàn tất!"
                                        runCatching {
                                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(res.deepLink)))
                                        }
                                        pollJob = scope.launch {
                                            var curOffset = res.offset
                                            val deadline = System.currentTimeMillis() + 90_000L
                                            while (System.currentTimeMillis() < deadline) {
                                                delay(2200L)
                                                val p = logExporter.pollTelegramLogin(res.nonce, curOffset)
                                                curOffset = p.nextOffset
                                                if (p.loggedIn) {
                                                    tgLoginStatus = "✓ Đăng nhập Telegram thành công!"
                                                    showTgDialog = false
                                                    if (pendingSendAfterLogin) {
                                                        pendingSendAfterLogin = false
                                                        triggerSendTelegram()
                                                    }
                                                    break
                                                }
                                            }
                                        }
                                    }
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (tgLoginBusy) "Đang kết nối..." else "Mở Telegram để đăng nhập (1 chạm)",
                                color = DuoColors.OnInkPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        if (tgDeepLink.isNotBlank()) {
                            Text(
                                text = "Mở link thủ công: $tgDeepLink",
                                fontSize = 10.5.sp,
                                color = Color(0xFF2AABEE),
                                modifier = Modifier.duoInteractive(RoundedCornerShape(6.dp)) {
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(tgDeepLink)))
                                    }
                                }
                            )
                        }

                        OutlinedTextField(
                            value = tgChatIdInput,
                            onValueChange = { tgChatIdInput = it },
                            label = { Text("Hoặc nhập Chat ID trực tiếp", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) {
                                    if (tgLoginBusy || tgChatIdInput.isBlank()) return@duoInteractive
                                    pollJob?.cancel()
                                    tgLoginBusy = true
                                    tgLoginStatus = "Đang lưu Chat ID..."
                                    scope.launch {
                                        val res = logExporter.saveManualTelegramLogin(tgBotTokenInput, tgChatIdInput)
                                        tgLoginBusy = false
                                        if (res.ok) {
                                            tgLoginStatus = res.message
                                            showTgDialog = false
                                            if (pendingSendAfterLogin) {
                                                pendingSendAfterLogin = false
                                                triggerSendTelegram()
                                            }
                                        } else {
                                            tgLoginStatus = res.error
                                        }
                                    }
                                }
                                .padding(vertical = 9.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("Lưu Chat ID & Đăng nhập", color = DuoColors.InkPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        }
                    }

                    if (tgLoginStatus.isNotBlank()) {
                        Text(text = tgLoginStatus, fontSize = 11.sp, color = DuoColors.Accent)
                    }
                }
            },
            confirmButton = {
                Text(
                    text = "Đóng",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary,
                    modifier = Modifier
                        .duoInteractive(CircleShape) {
                            pollJob?.cancel()
                            pollJob = null
                            showTgDialog = false
                        }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        )
    }
}

@Composable
private fun LogFilterChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) DuoColors.ActivePillBg else DuoColors.Surface)
            .border(1.dp, if (active) DuoColors.Accent else DuoColors.Hairline, CircleShape)
            .duoInteractive(CircleShape) { onClick() }
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            color = if (active) DuoColors.OnActivePill else DuoColors.InkPrimary
        )
    }
}
