package com.duo.remote.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Monitor
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class DuoResolutionOption(
    val id: String,
    val label: String,
    val detail: String,
    val fps: Int,
    val bitrateMbps: Int
)

val DUO_UNIFIED_RESOLUTIONS = listOf(
    DuoResolutionOption("auto", "Tự động", "Mặc định", 60, 10),
    DuoResolutionOption("360p", "360p", "640×360", 30, 2),
    DuoResolutionOption("480p", "480p", "854×480", 30, 3),
    DuoResolutionOption("720p", "720p", "1280×720", 60, 6),
    DuoResolutionOption("1080p", "1080p", "1920×1080", 60, 10),
    DuoResolutionOption("2k", "2K", "2560×1440", 60, 14),
    DuoResolutionOption("4k", "4K", "3840×2160", 60, 20)
)

val DUO_UNIFIED_INPUT_MODES = listOf(
    "touch" to "Cảm ứng",
    "trackpad" to "Chuột",
    "dpad_cursor" to "D-pad Cursor",
    "dpad_keys" to "D-pad Keys"
)

/**
 * Computes the recommended numeric resolution preset ID based on current live network throughput / RTT / USB.
 */
fun recommendResolutionPresetId(
    isUsb: Boolean,
    rttMs: Int,
    bandwidthMbps: Double = 0.0
): String {
    if (isUsb) return "2k"
    if (bandwidthMbps > 0.5) {
        return when {
            bandwidthMbps >= 60.0 && (rttMs <= 0 || rttMs < 20) -> "2k"
            bandwidthMbps >= 18.0 && (rttMs <= 0 || rttMs < 55) -> "1080p"
            bandwidthMbps >= 6.0 && (rttMs <= 0 || rttMs < 110) -> "720p"
            bandwidthMbps >= 2.5 -> "480p"
            else -> "360p"
        }
    }
    return when {
        rttMs in 1..15 -> "2k"
        rttMs in 16..45 -> "1080p"
        rttMs in 46..110 -> "720p"
        rttMs in 111..200 -> "480p"
        rttMs > 200 -> "360p"
        else -> "1080p"
    }
}

/**
 * Single Unified Control HUD Bar shared 1:1 between DUO Remote Control AND Embedded Windows RDP!
 * - Protocol switcher chip (`DUO ▾` / `RDP ▾`) to switch protocols on demand
 * - Icon-only Lock (View-only)
 * - Icon-only Rotate
 * - Icon-only Screen Resolution picker (`Tự động`, `360p`, `480p`, `720p`, `1080p`, `2K`, `4K`) with orange network-speed recommendation dot
 * - All 4 Input Modes (`Cảm ứng`, `Chuột`, `D-pad Cursor`, `D-pad Keys`)
 * - Keyboard icon
 * - FullscreenExit icon (minimizes fullscreen on DUO; exits cleanly on RDP)
 */
@Composable
fun DuoUnifiedControlToolbar(
    isPortraitHud: Boolean,
    protocolLabel: String, // "DUO" | "RDP"
    canSwitchToRdp: Boolean,
    telemetryText: String,
    viewOnlyLocked: Boolean,
    rotatedActive: Boolean,
    activeResPresetId: String,
    recommendedResPresetId: String,
    activeInputMode: String,
    keyboardOpen: Boolean,
    primaryFocusRequester: FocusRequester,
    toggleDot: @Composable () -> Unit,
    onSwitchProtocol: (String) -> Unit,
    onToggleLock: () -> Unit,
    onToggleRotate: () -> Unit,
    onSelectResolution: (DuoResolutionOption) -> Unit,
    onCycleInputMode: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onMinimizeOrExit: () -> Unit,
    modifier: Modifier = Modifier,
    showInputAssistToggle: Boolean = false,
    inputAssistEnabled: Boolean = true,
    onToggleInputAssist: () -> Unit = {}
) {
    var showProtocolMenu by remember { mutableStateOf(false) }
    var showResMenu by remember { mutableStateOf(false) }

    val iconBtnSize = if (isPortraitHud) 28.dp else 25.dp
    val iconSize = 14.dp
    val currentInputLabel = DUO_UNIFIED_INPUT_MODES.firstOrNull { it.first == activeInputMode }?.second ?: "Chuột"

    val protocolChip: @Composable () -> Unit = {
        Box {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0x33D95D24))
                    .border(1.dp, DuoColors.Accent, CircleShape)
                    .focusRequester(primaryFocusRequester)
                    .duoInteractive(CircleShape, focusColor = Color.White) {
                        showProtocolMenu = true
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = "$protocolLabel ▾",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = DuoColors.Accent,
                    maxLines = 1,
                    softWrap = false
                )
            }
            DropdownMenu(
                expanded = showProtocolMenu,
                onDismissRequest = { showProtocolMenu = false },
                containerColor = Color(0xF518181D)
            ) {
                listOf(
                    Triple("duo", "DUO H.264", "Mượt mọi thiết bị (USB / LAN / P2P 4G)"),
                    Triple("rdp", "Windows RDP", if (canSwitchToRdp) "Sắc nét nguyên bản cho Windows" else "Chỉ khả dụng cho Windows")
                ).forEach { (id, title, sub) ->
                    val isSelected = protocolLabel.equals(id, ignoreCase = true)
                    val enabled = id == "duo" || canSwitchToRdp
                    DropdownMenuItem(
                        enabled = enabled,
                        text = {
                            Column {
                                Text(
                                    text = title,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = when {
                                        isSelected -> DuoColors.Accent
                                        enabled -> Color.White
                                        else -> Color(0xFF70707A)
                                    }
                                )
                                Text(
                                    text = sub,
                                    fontSize = 10.sp,
                                    color = Color(0xFF9C9A96)
                                )
                            }
                        },
                        trailingIcon = if (isSelected) {
                            {
                                Icon(Icons.Default.Check, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(15.dp))
                            }
                        } else null,
                        onClick = {
                            showProtocolMenu = false
                            if (!isSelected && enabled) onSwitchProtocol(id)
                        }
                    )
                }
            }
        }
    }

    val lockIconBtn: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(iconBtnSize)
                .clip(CircleShape)
                .background(if (viewOnlyLocked) DuoColors.Accent else Color(0xFF1E1E24))
                .border(1.dp, if (viewOnlyLocked) DuoColors.Accent else Color(0x28FFFFFF), CircleShape)
                .duoInteractive(CircleShape, focusColor = if (viewOnlyLocked) Color.White else DuoColors.Accent) { onToggleLock() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (viewOnlyLocked) Icons.Default.Lock else Icons.Default.LockOpen,
                contentDescription = "Khóa cảm ứng",
                tint = if (viewOnlyLocked) Color.White else DuoColors.Accent,
                modifier = Modifier.size(iconSize)
            )
        }
    }

    val rotateIconBtn: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(iconBtnSize)
                .clip(CircleShape)
                .background(if (rotatedActive) DuoColors.Accent else Color(0xFF1E1E24))
                .border(1.dp, if (rotatedActive) DuoColors.Accent else Color(0x28FFFFFF), CircleShape)
                .duoInteractive(CircleShape, focusColor = if (rotatedActive) Color.White else DuoColors.Accent) { onToggleRotate() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.ScreenRotation,
                contentDescription = "Xoay màn hình",
                tint = if (rotatedActive) Color.White else Color.White,
                modifier = Modifier.size(iconSize)
            )
        }
    }

    val screenIconBtn: @Composable () -> Unit = {
        Box {
            Box(
                modifier = Modifier
                    .size(iconBtnSize)
                    .clip(CircleShape)
                    .background(if (activeResPresetId != "auto") DuoColors.Accent else Color(0xFF1E1E24))
                    .border(1.dp, if (activeResPresetId != "auto") DuoColors.Accent else Color(0x28FFFFFF), CircleShape)
                    .duoInteractive(CircleShape, focusColor = if (activeResPresetId != "auto") Color.White else DuoColors.Accent) {
                        showResMenu = true
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Monitor,
                    contentDescription = "Độ phân giải màn hình",
                    tint = Color.White,
                    modifier = Modifier.size(iconSize)
                )
            }
            DropdownMenu(
                expanded = showResMenu,
                onDismissRequest = { showResMenu = false },
                containerColor = Color(0xF518181D)
            ) {
                DUO_UNIFIED_RESOLUTIONS.forEach { opt ->
                    val selected = activeResPresetId.equals(opt.id, ignoreCase = true)
                    val recommended = recommendedResPresetId.equals(opt.id, ignoreCase = true)
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Text(
                                    text = opt.label,
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected || recommended) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) DuoColors.Accent else Color.White
                                )
                                Text(
                                    text = opt.detail,
                                    fontSize = 10.sp,
                                    color = Color(0xFF9C9A96)
                                )
                                if (recommended) {
                                    Spacer(Modifier.width(2.dp))
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(DuoColors.Accent)
                                    )
                                }
                            }
                        },
                        trailingIcon = if (selected) {
                            {
                                Icon(Icons.Default.Check, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(15.dp))
                            }
                        } else null,
                        onClick = {
                            showResMenu = false
                            onSelectResolution(opt)
                        }
                    )
                }
            }
        }
    }

    val inputModeChip: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color(0xFF1E1E24))
                .border(1.dp, DuoColors.Accent.copy(alpha = 0.55f), CircleShape)
                .duoInteractive(CircleShape) { onCycleInputMode() }
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = currentInputLabel,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = DuoColors.Accent,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    val inputAssistChip: @Composable () -> Unit = {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(if (inputAssistEnabled) Color(0x33D95D24) else Color(0xFF1E1E24))
                .border(
                    1.dp,
                    if (inputAssistEnabled) DuoColors.Accent else Color(0x28FFFFFF),
                    CircleShape
                )
                .duoInteractive(CircleShape, focusColor = Color.White) { onToggleInputAssist() }
                .padding(horizontal = 7.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (inputAssistEnabled) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                contentDescription = "Hỗ trợ nhập",
                tint = if (inputAssistEnabled) DuoColors.Accent else Color(0xFFB5B2AC),
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = "Hỗ trợ nhập",
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (inputAssistEnabled) DuoColors.Accent else Color(0xFFEAE7E0),
                maxLines = 1,
                softWrap = false
            )
        }
    }

    val keyboardBtn: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(iconBtnSize)
                .clip(CircleShape)
                .background(if (keyboardOpen) DuoColors.Accent else Color(0xFF1E1E24))
                .border(1.dp, if (keyboardOpen) DuoColors.Accent else Color(0x28FFFFFF), CircleShape)
                .duoInteractive(CircleShape, focusColor = if (keyboardOpen) Color.White else DuoColors.Accent) { onToggleKeyboard() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Keyboard,
                contentDescription = "Bàn phím",
                tint = Color.White,
                modifier = Modifier.size(iconSize)
            )
        }
    }

    val exitBtn: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .size(iconBtnSize)
                .clip(CircleShape)
                .background(Color(0xFF1E1E24))
                .border(1.dp, Color(0x28FFFFFF), CircleShape)
                .duoInteractive(CircleShape) { onMinimizeOrExit() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.FullscreenExit,
                contentDescription = if (protocolLabel == "RDP") "Thoát RDP" else "Thu nhỏ màn hình",
                tint = Color.White,
                modifier = Modifier.size(15.dp)
            )
        }
    }

    if (isPortraitHud) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xE00A0A0D))
                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(18.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    toggleDot()
                    protocolChip()
                    Text(
                        text = telemetryText,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFFEAE7E0),
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    keyboardBtn()
                    exitBtn()
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                lockIconBtn()
                rotateIconBtn()
                screenIconBtn()
                inputModeChip()
                if (showInputAssistToggle) inputAssistChip()
            }
        }
    } else {
        Row(
            modifier = modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            toggleDot()
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(Color(0xCC0A0A0D))
                    .border(1.dp, Color(0x30FFFFFF), CircleShape)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                protocolChip()
                Text(
                    text = telemetryText,
                    fontSize = 10.5.sp,
                    color = Color(0xFFEAE7E0),
                    maxLines = 1,
                    softWrap = false
                )
                lockIconBtn()
                rotateIconBtn()
                screenIconBtn()
                inputModeChip()
                if (showInputAssistToggle) inputAssistChip()
                keyboardBtn()
                exitBtn()
            }
        }
    }
}

/**
 * Full-featured Windows Keyboard Accessory Bar floating right above Android's soft keyboard!
 * Provides sticky Ctrl / Alt / Shift / Win modifiers (tap = one-shot combo with next key,
 * long-press = locked), full navigation/edit keys, instant Copy/Cut/Paste/SelectAll/Undo/Redo,
 * and an F1..F12 + Windows System Shortcuts menu (Alt+Tab, Ctrl+Shift+Esc, Win+D/E/R/L, PrtSc).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DuoWindowsKeyboardAccessoryBar(
    ctrlMode: Int,   // 0 = off, 1 = one-shot, 2 = locked
    altMode: Int,
    shiftMode: Int,
    winMode: Int,
    onToggleCtrl: (lock: Boolean) -> Unit,
    onToggleAlt: (lock: Boolean) -> Unit,
    onToggleShift: (lock: Boolean) -> Unit,
    onToggleWin: (lock: Boolean) -> Unit,
    onSendKey: (String) -> Unit,
    onSendCombo: (code: String, key: String, vk: Int, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean) -> Unit,
    onSelectAll: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onPaste: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onHideKeyboard: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showFnMenu by remember { mutableStateOf(false) }

    @Composable
    fun ModPill(label: String, mode: Int, onTap: () -> Unit, onLongPress: () -> Unit) {
        val active = mode > 0
        val locked = mode == 2
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(if (active) DuoColors.Accent else Color(0xFF24242A))
                .border(
                    width = if (locked) 1.5.dp else 1.dp,
                    color = if (locked) Color.White else if (active) DuoColors.Accent else Color(0x28FFFFFF),
                    shape = CircleShape
                )
                .combinedClickable(
                    onClick = onTap,
                    onLongClick = onLongPress
                )
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = if (locked) "$label●" else label,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (active) DuoColors.OnAccent else Color.White,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    @Composable
    fun ActionPill(label: String, accent: Boolean = false, onClick: () -> Unit) {
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(if (accent) DuoColors.Accent else Color(0xFF24242A))
                .duoInteractive(CircleShape) { onClick() }
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = label,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (accent) DuoColors.OnAccent else Color.White,
                maxLines = 1,
                softWrap = false
            )
        }
    }

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(Color(0xEE121216))
            .border(1.dp, Color(0x66EA6526), CircleShape)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ModPill("Ctrl", ctrlMode, { onToggleCtrl(false) }, { onToggleCtrl(true) })
        ModPill("Alt", altMode, { onToggleAlt(false) }, { onToggleAlt(true) })
        ModPill("Shift", shiftMode, { onToggleShift(false) }, { onToggleShift(true) })
        ModPill("Win", winMode, { onToggleWin(false) }, { onToggleWin(true) })

        ActionPill("Esc") { onSendKey("Escape") }
        ActionPill("Tab") { onSendKey("Tab") }
        ActionPill("←") { onSendKey("ArrowLeft") }
        ActionPill("↑") { onSendKey("ArrowUp") }
        ActionPill("↓") { onSendKey("ArrowDown") }
        ActionPill("→") { onSendKey("ArrowRight") }
        ActionPill("Del") { onSendKey("Delete") }
        ActionPill("Home") { onSendKey("Home") }
        ActionPill("End") { onSendKey("End") }

        ActionPill("Chọn hết") { onSelectAll() }
        ActionPill("Chép") { onCopy() }
        ActionPill("Cắt") { onCut() }
        ActionPill("Dán") { onPaste() }
        ActionPill("Hoàn tác") { onUndo() }
        ActionPill("Làm lại") { onRedo() }

        Box {
            ActionPill("Fn ▾") { showFnMenu = true }
            DropdownMenu(
                expanded = showFnMenu,
                onDismissRequest = { showFnMenu = false },
                containerColor = Color(0xF518181D)
            ) {
                listOf(
                    "Alt+Tab (Chuyển cửa sổ)" to { onSendCombo("Tab", "Tab", 0x09, false, true, false, false) },
                    "Alt+F4 (Đóng cửa sổ)" to { onSendCombo("F4", "F4", 0x73, false, true, false, false) },
                    "Ctrl+Shift+Esc (Task Mgr)" to { onSendCombo("Escape", "Escape", 0x1B, true, false, true, false) },
                    "Win+D (Màn hình chính)" to { onSendCombo("KeyD", "d", 0x44, false, false, false, true) },
                    "Win+E (File Explorer)" to { onSendCombo("KeyE", "e", 0x45, false, false, false, true) },
                    "Win+R (Run)" to { onSendCombo("KeyR", "r", 0x52, false, false, false, true) },
                    "Win+V (Lịch sử Clipboard)" to { onSendCombo("KeyV", "v", 0x56, false, false, false, true) },
                    "PrtSc (Chụp màn hình)" to { onSendCombo("PrintScreen", "PrintScreen", 0x2C, false, false, false, false) },
                    "PageUp" to { onSendKey("PageUp") },
                    "PageDown" to { onSendKey("PageDown") },
                    "Insert" to { onSendKey("Insert") }
                ).forEach { (title, act) ->
                    DropdownMenuItem(
                        text = { Text(title, fontSize = 12.sp, color = Color.White) },
                        onClick = { showFnMenu = false; act() }
                    )
                }
                for (fn in 1..12) {
                    val fName = "F$fn"
                    val vk = 0x70 + (fn - 1)
                    DropdownMenuItem(
                        text = { Text(fName, fontSize = 12.sp, color = DuoColors.Accent, fontWeight = FontWeight.SemiBold) },
                        onClick = {
                            showFnMenu = false
                            onSendCombo(fName, fName, vk, ctrlMode > 0, altMode > 0, shiftMode > 0, winMode > 0)
                        }
                    )
                }
            }
        }

        ActionPill("Ẩn", accent = true) { onHideKeyboard() }
    }
}
