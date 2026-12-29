package com.duo.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Mouse
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Unified Keyboard & Windows 11 Precision Touchpad Settings Dialog.
 * Lives directly inside Keyboard Settings (accessible from the Virtual Keyboard top bar
 * and External Monitor Touchpad header) and matches every toggle/gesture from Windows 11 Touchpad!
 */
@Composable
fun DuoKeyboardAndTouchpadSettingsDialog(
    onDismiss: () -> Unit,
    autoShowHideKeyboard: Boolean = true,
    onToggleAutoShowHideKeyboard: (() -> Unit)? = null,
    voiceLangLabel: String? = null,
    onToggleVoiceLang: (() -> Unit)? = null,
    onWindowsVoiceTyping: (() -> Unit)? = null,
    onSendPresetCombo: ((code: String, key: String, vk: Int, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean) -> Unit)? = null
) {
    val context = LocalContext.current
    remember(context) { DuoTouchpadPrefs.ensureLoaded(context) }
    val settings by DuoTouchpadPrefs.settings.collectAsState()
    val peripherals = remember(context) { WindowsTouchpadEngine.inspectConnectedPeripherals(context) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .heightIn(max = 620.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xF716161B))
                .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(20.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.Keyboard, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(19.dp))
                    Text(
                        text = "Cài đặt Bàn phím & Touchpad",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF26262E))
                        .duoInteractive(CircleShape) { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = "Đóng", tint = Color.White, modifier = Modifier.size(16.dp))
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Connected USB / Bluetooth / 2.4GHz peripherals banner
                PeripheralStatusCard(peripherals = peripherals)

                // Section 1: Keyboard & Portrait Auto-Zoom
                SettingsSectionHeader("Bàn phím & Thu phóng nhập liệu")
                SettingsCard {
                    if (onToggleAutoShowHideKeyboard != null) {
                        TouchpadCheckRow(
                            label = "Bàn phím tự ẩn/hiện",
                            checked = autoShowHideKeyboard,
                            onToggle = onToggleAutoShowHideKeyboard
                        )
                    }
                    TouchpadCheckRow(
                        label = "Bàn phím thu gọn làm mặc định",
                        checked = settings.compactKeyboardDefault,
                        onToggle = {
                            DuoTouchpadPrefs.update(context) { it.copy(compactKeyboardDefault = !it.compactKeyboardDefault) }
                        }
                    )
                    TouchpadCheckRow(
                        label = "Màn hình dọc: tự zoom vào khung nhập (Enter để thu lại)",
                        checked = settings.portraitAutoZoomInput,
                        onToggle = {
                            DuoTouchpadPrefs.update(context) { it.copy(portraitAutoZoomInput = !it.portraitAutoZoomInput) }
                        }
                    )
                    if (voiceLangLabel != null && onToggleVoiceLang != null) {
                        SettingsActionRow(
                            label = "Ngôn ngữ nhập giọng nói",
                            buttonText = if (voiceLangLabel == "VI") "Tiếng Việt (VI)" else "English (EN)",
                            onClick = onToggleVoiceLang
                        )
                    }
                    if (onSendPresetCombo != null) {
                        QuickWinShortcutsStrip(
                            onWindowsVoiceTyping = onWindowsVoiceTyping,
                            onSendPresetCombo = { c, k, vk, ctrl, alt, shift, meta ->
                                onSendPresetCombo(c, k, vk, ctrl, alt, shift, meta)
                                onDismiss()
                            }
                        )
                    }
                }

                // Section 2: Master Touchpad + External Display + Reset
                SettingsSectionHeader("Touchpad Windows & Màn hình ngoài")
                SettingsCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.TouchApp, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(17.dp))
                            Text("Touchpad", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                        Switch(
                            checked = settings.enabled,
                            onCheckedChange = { v -> DuoTouchpadPrefs.update(context) { it.copy(enabled = v) } },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = DuoColors.OnAccent,
                                checkedTrackColor = DuoColors.Accent
                            )
                        )
                    }
                    TouchpadCheckRow(
                        label = "Giữ bật touchpad khi đã kết nối chuột ngoài",
                        checked = settings.leaveOnWithMouse,
                        onToggle = { DuoTouchpadPrefs.update(context) { it.copy(leaveOnWithMouse = !it.leaveOnWithMouse) } }
                    )
                    TouchpadCheckRow(
                        label = "Tự biến điện thoại thành Touchpad khi nối màn hình ngoài",
                        checked = settings.autoTouchpadOnExternalDisplay,
                        onToggle = {
                            DuoTouchpadPrefs.update(context) { it.copy(autoTouchpadOnExternalDisplay = !it.autoTouchpadOnExternalDisplay) }
                        }
                    )
                    HorizontalDivider(color = Color(0x18FFFFFF))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Đặt lại cài đặt & cử chỉ Touchpad về mặc định",
                            fontSize = 11.5.sp,
                            color = Color(0xFFB8B8C2),
                            modifier = Modifier.weight(1f)
                        )
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF2B2B34))
                                .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(8.dp))
                                .duoInteractive(RoundedCornerShape(8.dp)) {
                                    DuoTouchpadPrefs.reset(context)
                                    if (!autoShowHideKeyboard) onToggleAutoShowHideKeyboard?.invoke()
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Outlined.RestartAlt, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                            Text("Reset", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                    }
                }

                // Section 3: Cursor Speed & Taps
                SettingsSectionHeader("Cử chỉ & Tương tác · Chạm (Taps)")
                SettingsCard {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Tốc độ con trỏ (Cursor speed)", fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.Medium)
                            Text("${(settings.cursorSpeed * 100).toInt()}%", fontSize = 11.5.sp, color = DuoColors.Accent, fontWeight = FontWeight.Bold)
                        }
                        Slider(
                            value = settings.cursorSpeed,
                            onValueChange = { v -> DuoTouchpadPrefs.update(context) { it.copy(cursorSpeed = v) } },
                            valueRange = 0.5f..3.0f,
                            colors = SliderDefaults.colors(
                                thumbColor = DuoColors.Accent,
                                activeTrackColor = DuoColors.Accent,
                                inactiveTrackColor = Color(0xFF34343E)
                            )
                        )
                    }
                    TouchpadDropdownRow(
                        label = "Độ nhạy Touchpad",
                        selectedKey = settings.sensitivity,
                        options = listOf(
                            "most" to "Rất nhạy (Most)",
                            "high" to "Cao (High)",
                            "medium" to "Trung bình (Medium)",
                            "low" to "Thấp (Low)"
                        ),
                        onSelect = { k -> DuoTouchpadPrefs.update(context) { it.copy(sensitivity = k) } }
                    )
                    TouchpadCheckRow(
                        label = "Chạm 1 ngón để nhấp chuột trái",
                        checked = settings.tapSingleClick,
                        onToggle = { DuoTouchpadPrefs.update(context) { it.copy(tapSingleClick = !it.tapSingleClick) } }
                    )
                    TouchpadCheckRow(
                        label = "Chạm 2 ngón để nhấp chuột phải",
                        checked = settings.tapTwoFingerRightClick,
                        onToggle = { DuoTouchpadPrefs.update(context) { it.copy(tapTwoFingerRightClick = !it.tapTwoFingerRightClick) } }
                    )
                    TouchpadCheckRow(
                        label = "Chạm 2 lần rồi kéo để chọn / bôi đen",
                        checked = settings.tapTwiceDragSelect,
                        onToggle = { DuoTouchpadPrefs.update(context) { it.copy(tapTwiceDragSelect = !it.tapTwiceDragSelect) } }
                    )
                    TouchpadCheckRow(
                        label = "Nhấn góc dưới bên phải touchpad để chuột phải",
                        checked = settings.lowerRightCornerRightClick,
                        onToggle = { DuoTouchpadPrefs.update(context) { it.copy(lowerRightCornerRightClick = !it.lowerRightCornerRightClick) } }
                    )
                }

                // Section 4: Scroll & Zoom
                SettingsSectionHeader("Cuộn & Phóng to (Scroll & Zoom)")
                SettingsCard {
                    TouchpadCheckRow(
                        label = "Kéo 2 ngón song song để cuộn trang",
                        checked = settings.twoFingerScroll,
                        onToggle = { DuoTouchpadPrefs.update(context) { it.copy(twoFingerScroll = !it.twoFingerScroll) } }
                    )
                    TouchpadDropdownRow(
                        label = "Hướng cuộn",
                        selectedKey = settings.scrollDirection,
                        options = listOf(
                            "down_scrolls_up" to "Vuốt xuống để cuộn lên",
                            "down_scrolls_down" to "Vuốt xuống để cuộn xuống"
                        ),
                        onSelect = { k -> DuoTouchpadPrefs.update(context) { it.copy(scrollDirection = k) } }
                    )
                    TouchpadCheckRow(
                        label = "Chụm / kéo giãn 2 ngón để phóng to màn hình",
                        checked = settings.pinchToZoom,
                        onToggle = { DuoTouchpadPrefs.update(context) { it.copy(pinchToZoom = !it.pinchToZoom) } }
                    )
                }

                // Section 5: Three-finger gestures
                SettingsSectionHeader("Cử chỉ 3 ngón tay (Three-finger)")
                SettingsCard {
                    TouchpadDropdownRow(
                        label = "Vuốt 3 ngón (Swipes)",
                        selectedKey = settings.threeFingerSwipe,
                        options = SWIPE_OPTIONS,
                        onSelect = { k -> DuoTouchpadPrefs.update(context) { it.copy(threeFingerSwipe = k) } }
                    )
                    SwipeLegendHint(settings.threeFingerSwipe)
                    TouchpadDropdownRow(
                        label = "Chạm 3 ngón (Taps)",
                        selectedKey = settings.threeFingerTap,
                        options = TAP_OPTIONS,
                        onSelect = { k -> DuoTouchpadPrefs.update(context) { it.copy(threeFingerTap = k) } }
                    )
                }

                // Section 6: Four-finger gestures
                SettingsSectionHeader("Cử chỉ 4 ngón tay (Four-finger)")
                SettingsCard {
                    TouchpadDropdownRow(
                        label = "Vuốt 4 ngón (Swipes)",
                        selectedKey = settings.fourFingerSwipe,
                        options = SWIPE_OPTIONS,
                        onSelect = { k -> DuoTouchpadPrefs.update(context) { it.copy(fourFingerSwipe = k) } }
                    )
                    SwipeLegendHint(settings.fourFingerSwipe)
                    TouchpadDropdownRow(
                        label = "Chạm 4 ngón (Taps)",
                        selectedKey = settings.fourFingerTap,
                        options = TAP_OPTIONS,
                        onSelect = { k -> DuoTouchpadPrefs.update(context) { it.copy(fourFingerTap = k) } }
                    )
                }
            }
        }
    }
}

private val SWIPE_OPTIONS = listOf(
    "switch_apps" to "Chuyển ứng dụng & Hiện desktop",
    "switch_desktops" to "Chuyển Desktop & Hiện desktop",
    "audio_volume" to "Âm lượng & Chuyển bài nhạc",
    "nothing" to "Không làm gì"
)

private val TAP_OPTIONS = listOf(
    "open_search" to "Mở tìm kiếm (Win+S)",
    "notifications" to "Trung tâm thông báo (Win+N)",
    "middle_click" to "Nhấp chuột giữa",
    "play_pause" to "Phát / Tạm dừng nhạc",
    "nothing" to "Không làm gì"
)

@Composable
private fun PeripheralStatusCard(peripherals: ConnectedPeripheralsInfo) {
    val active = peripherals.hasExternalMouse || peripherals.hasExternalKeyboard
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) Color(0x22EA6526) else Color(0xFF1F1F26))
            .border(1.dp, if (active) DuoColors.Accent.copy(alpha = 0.55f) else Color(0x1FFFFFFF), RoundedCornerShape(12.dp))
            .padding(horizontal = 11.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = Icons.Outlined.Mouse,
            contentDescription = null,
            tint = if (active) DuoColors.Accent else Color(0xFF9C9CA6),
            modifier = Modifier.size(16.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (active) "Ngoại vi USB / Bluetooth / 2.4GHz đang hoạt động" else "Hỗ trợ đầy đủ Chuột & Phím cứng USB / BT / 2.4GHz",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Text(
                text = if (active) {
                    (peripherals.mouseNames + peripherals.keyboardNames).joinToString(" · ")
                } else {
                    "Cắm USB-C Hub, đầu thu 2.4GHz hoặc ghép nối Bluetooth để dùng ngay"
                },
                fontSize = 10.5.sp,
                color = Color(0xFFAFAFB9)
            )
        }
    }
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        fontSize = 11.5.sp,
        fontWeight = FontWeight.Bold,
        color = DuoColors.Accent,
        modifier = Modifier.padding(start = 2.dp)
    )
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF1F1F26))
            .border(1.dp, Color(0x1AFFFFFF), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        content()
    }
}

@Composable
private fun TouchpadCheckRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .duoInteractive(RoundedCornerShape(8.dp)) { onToggle() }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = DuoColors.Accent,
                uncheckedColor = Color(0xFF7A7A86),
                checkmarkColor = DuoColors.OnAccent
            ),
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(9.dp))
        Text(text = label, fontSize = 12.sp, color = Color(0xFFEAEAF0), lineHeight = 15.sp)
    }
}

@Composable
private fun SettingsActionRow(label: String, buttonText: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 12.sp, color = Color(0xFFEAEAF0))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF2B2B34))
                .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(8.dp))
                .duoInteractive(RoundedCornerShape(8.dp)) { onClick() }
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Text(buttonText, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.Accent)
        }
    }
}

@Composable
private fun TouchpadDropdownRow(
    label: String,
    selectedKey: String,
    options: List<Pair<String, String>>,
    onSelect: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == selectedKey }?.second ?: selectedKey

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, fontSize = 12.sp, color = Color(0xFFEAEAF0), modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Box {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF2B2B34))
                    .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(8.dp))
                    .duoInteractive(RoundedCornerShape(8.dp)) { expanded = true }
                    .padding(horizontal = 10.dp, vertical = 5.dp)
            ) {
                Text("$selectedLabel ▾", fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1)
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                containerColor = Color(0xF722222A)
            ) {
                options.forEach { (k, title) ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = title,
                                fontSize = 12.sp,
                                color = if (k == selectedKey) DuoColors.Accent else Color.White,
                                fontWeight = if (k == selectedKey) FontWeight.Bold else FontWeight.Normal
                            )
                        },
                        onClick = {
                            expanded = false
                            onSelect(k)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SwipeLegendHint(mode: String) {
    val lines = when (mode) {
        "switch_apps" -> "↑ Đa nhiệm (Win+Tab) · ↓ Màn hình chính (Win+D) · ←/→ Chuyển ứng dụng (Alt+Tab)"
        "switch_desktops" -> "↑ Đa nhiệm (Win+Tab) · ↓ Màn hình chính (Win+D) · ←/→ Chuyển Desktop (Ctrl+Win+←/→)"
        "audio_volume" -> "↑ Tăng âm · ↓ Giảm âm · ← Bài trước · → Bài tiếp"
        else -> "Tắt thao tác vuốt"
    }
    Text(
        text = lines,
        fontSize = 10.5.sp,
        color = Color(0xFF9C9CA8),
        lineHeight = 14.sp
    )
}

@Composable
private fun QuickWinShortcutsStrip(
    onWindowsVoiceTyping: (() -> Unit)?,
    onSendPresetCombo: (code: String, key: String, vk: Int, ctrl: Boolean, alt: Boolean, shift: Boolean, meta: Boolean) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        HorizontalDivider(color = Color(0x18FFFFFF))
        Text("Phím tắt Windows nhanh", fontSize = 11.sp, color = Color(0xFFA5A5B0), fontWeight = FontWeight.SemiBold)
        val shortcuts = listOf(
            "Alt+Tab" to { onSendPresetCombo("Tab", "Tab", 0x09, false, true, false, false) },
            "Alt+F4" to { onSendPresetCombo("F4", "F4", 0x73, false, true, false, false) },
            "Task Mgr" to { onSendPresetCombo("Escape", "Escape", 0x1B, true, false, true, false) },
            "Win+D" to { onSendPresetCombo("KeyD", "d", 0x44, false, false, false, true) },
            "Win+E" to { onSendPresetCombo("KeyE", "e", 0x45, false, false, false, true) },
            "Win+R" to { onSendPresetCombo("KeyR", "r", 0x52, false, false, false, true) },
            "Win+L" to { onSendPresetCombo("KeyL", "l", 0x4C, false, false, false, true) },
            "PrtSc" to { onSendPresetCombo("PrintScreen", "PrintScreen", 0x2C, false, false, false, false) }
        ) + (if (onWindowsVoiceTyping != null) listOf("Win+H (PC)" to onWindowsVoiceTyping) else emptyList())

        shortcuts.chunked(3).forEach { rowItems ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                rowItems.forEach { (title, act) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF2A2A33))
                            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(8.dp))
                            .duoInteractive(RoundedCornerShape(8.dp)) { act() }
                            .padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(title, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = Color.White, maxLines = 1)
                    }
                }
                repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        Spacer(Modifier.height(2.dp))
    }
}
