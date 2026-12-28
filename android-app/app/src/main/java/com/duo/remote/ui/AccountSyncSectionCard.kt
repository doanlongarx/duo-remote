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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.rounded.Monitor
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.network.AndroidAccountSyncSnapshot
import com.duo.remote.network.SyncedAccountDevice

/**
 * Optional Gmail / Phone Account Sync card for Android DUO.
 * - Never blocks local LAN / Hotspot / USB Type-C usage when signed out.
 * - When signed in, displays all devices signed into the same Gmail/Phone account
 *   with 1-tap Remote Desktop (RDP), DUO 4G, and LAN buttons, plus syncs app settings.
 */
@Composable
fun AccountSyncSectionCard(
    accountSync: AndroidAccountSyncSnapshot,
    onSignIn: (type: String, identifier: String, syncPassword: String) -> Pair<Boolean, String?>,
    onSignOut: () -> Unit,
    onSyncNow: () -> Unit,
    onConnectRdp: (SyncedAccountDevice) -> Unit,
    onConnectDuo: (SyncedAccountDevice) -> Unit,
    onConnectLan: (SyncedAccountDevice) -> Unit
) {
    var expanded by remember(accountSync.signedIn) { mutableStateOf(accountSync.signedIn) }
    var loginType by remember { mutableStateOf("email") } // "email" | "phone"
    var identifier by remember { mutableStateOf("") }
    var syncPassword by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var localError by remember { mutableStateOf<String?>(null) }

    val otherDevices = accountSync.devices.filter { !it.isSelf }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(DuoColors.Surface)
            .border(
                1.dp,
                if (accountSync.signedIn) DuoColors.Accent.copy(alpha = 0.55f) else DuoColors.Hairline,
                RoundedCornerShape(18.dp)
            )
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header row (clickable to expand/collapse)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .duoInteractive(RoundedCornerShape(10.dp)) { expanded = !expanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(if (accountSync.signedIn) DuoColors.Accent else DuoColors.Canvas),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = if (accountSync.signedIn) DuoColors.OnAccent else DuoColors.Accent,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (accountSync.signedIn) {
                            "Tài khoản: ${accountSync.identifier}"
                        } else {
                            "Đồng bộ tài khoản (Gmail / Điện thoại)"
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (accountSync.signedIn) {
                            accountSync.statusMessage
                        } else {
                            "Tùy chọn · Không đăng nhập vẫn dùng LAN / Hotspot / USB bình thường"
                        },
                        fontSize = 11.sp,
                        color = if (accountSync.lastError != null) Color(0xFFEF4444) else DuoColors.InkSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Icon(
                imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = DuoColors.InkSecondary,
                modifier = Modifier.size(20.dp)
            )
        }

        if (expanded) {
            if (!accountSync.signedIn) {
                var editingId by remember { mutableStateOf(false) }
                var editingPass by remember { mutableStateOf(false) }
                val emailModeFocus = remember { FocusRequester() }
                val phoneModeFocus = remember { FocusRequester() }
                val idFieldFocus = remember { FocusRequester() }
                val passFieldFocus = remember { FocusRequester() }
                val eyeBtnFocus = remember { FocusRequester() }
                val signInBtnFocus = remember { FocusRequester() }

                // Login type selector: Gmail vs Phone
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        Triple("email", "Gmail / Email", emailModeFocus),
                        Triple("phone", "Số điện thoại", phoneModeFocus)
                    ).forEach { (mode, label, modeFocus) ->
                        val active = loginType == mode
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CircleShape)
                                .background(if (active) DuoColors.Accent else DuoColors.Canvas)
                                .border(1.dp, if (active) DuoColors.Accent else DuoColors.Hairline, CircleShape)
                                .focusRequester(modeFocus)
                                .focusProperties {
                                    down = idFieldFocus
                                    if (mode == "email") right = phoneModeFocus else left = emailModeFocus
                                }
                                .duoInteractive(
                                    shape = CircleShape,
                                    focusColor = if (active) Color.White else DuoColors.Accent
                                ) {
                                    loginType = mode
                                    localError = null
                                }
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (active) DuoColors.OnAccent else DuoColors.InkPrimary
                            )
                        }
                    }
                }

                DuoDpadOutlinedTextField(
                    value = identifier,
                    onValueChange = {
                        identifier = it
                        localError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    focusRequester = idFieldFocus,
                    up = if (loginType == "email") emailModeFocus else phoneModeFocus,
                    down = passFieldFocus,
                    editing = editingId,
                    onEditingChange = { editingId = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (loginType == "email") KeyboardType.Email else KeyboardType.Phone,
                        imeAction = ImeAction.Next
                    ),
                    keyboardActions = KeyboardActions(
                        onNext = {
                            editingId = false
                            editingPass = true
                        }
                    ),
                    onEnterWhileEditing = {
                        editingId = false
                        editingPass = true
                    },
                    label = {
                        Text(
                            if (loginType == "email") "Địa chỉ Gmail / Email" else "Số điện thoại",
                            fontSize = 12.sp
                        )
                    },
                    placeholder = {
                        Text(
                            if (loginType == "email") "tenban@gmail.com" else "0901 234 567 hoặc +84...",
                            fontSize = 12.sp
                        )
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DuoColors.Accent,
                        unfocusedBorderColor = DuoColors.Hairline,
                        focusedTextColor = DuoColors.InkPrimary,
                        unfocusedTextColor = DuoColors.InkPrimary
                    )
                )

                DuoDpadOutlinedTextField(
                    value = syncPassword,
                    onValueChange = {
                        syncPassword = it
                        localError = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    focusRequester = passFieldFocus,
                    up = idFieldFocus,
                    down = signInBtnFocus,
                    right = eyeBtnFocus,
                    editing = editingPass,
                    onEditingChange = { editingPass = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            editingPass = false
                            val (ok, err) = onSignIn(loginType, identifier, syncPassword)
                            if (!ok) localError = err
                        }
                    ),
                    onEnterWhileEditing = {
                        editingPass = false
                        val (ok, err) = onSignIn(loginType, identifier, syncPassword)
                        if (!ok) localError = err
                    },
                    label = { Text("Mật khẩu đồng bộ (mã hóa E2EE)", fontSize = 12.sp) },
                    placeholder = { Text("Dùng cùng mật khẩu trên PC & Android (≥ 4 ký tự)", fontSize = 11.5.sp) },
                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(
                            onClick = { showPassword = !showPassword },
                            modifier = Modifier
                                .focusRequester(eyeBtnFocus)
                                .focusProperties {
                                    up = idFieldFocus
                                    down = signInBtnFocus
                                    left = passFieldFocus
                                }
                                .duoFocusRing(CircleShape)
                        ) {
                            Icon(
                                if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = null,
                                tint = DuoColors.InkSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = DuoColors.Accent,
                        unfocusedBorderColor = DuoColors.Hairline,
                        focusedTextColor = DuoColors.InkPrimary,
                        unfocusedTextColor = DuoColors.InkPrimary
                    )
                )

                val errText = localError ?: accountSync.lastError
                if (!errText.isNullOrBlank()) {
                    Text(
                        text = errText,
                        fontSize = 11.5.sp,
                        color = Color(0xFFEF4444)
                    )
                }

                Button(
                    onClick = {
                        val (ok, err) = onSignIn(loginType, identifier, syncPassword)
                        if (!ok) localError = err
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .focusRequester(signInBtnFocus)
                        .focusProperties { up = passFieldFocus }
                        .duoFocusRing(CircleShape, Color.White),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DuoColors.Accent,
                        contentColor = DuoColors.OnAccent
                    )
                ) {
                    Text(
                        text = "Đăng nhập & Đồng bộ thiết bị + Cài đặt",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            } else {
                // Signed-in actions row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onSyncNow,
                        modifier = Modifier.weight(1f).duoFocusRing(CircleShape),
                        shape = CircleShape
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = null,
                            tint = DuoColors.Accent,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Đồng bộ ngay", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                    }
                    OutlinedButton(
                        onClick = onSignOut,
                        modifier = Modifier.weight(1f).duoFocusRing(CircleShape),
                        shape = CircleShape
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.Logout,
                            contentDescription = null,
                            tint = DuoColors.InkSecondary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Đăng xuất", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkSecondary)
                    }
                }

                // Synced devices list
                if (otherDevices.isEmpty()) {
                    Text(
                        text = "Chưa có thiết bị nào khác đăng nhập cùng tài khoản này. Đăng nhập cùng Gmail / SĐT & mật khẩu đồng bộ trên Windows PC để kết nối 1 chạm không cần gõ mã!",
                        fontSize = 11.5.sp,
                        color = DuoColors.InkSecondary
                    )
                } else {
                    Text(
                        text = "Thiết bị trong tài khoản (${otherDevices.size})",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkPrimary
                    )
                    otherDevices.forEach { dev ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(DuoColors.Canvas)
                                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(14.dp))
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(if (dev.online) Color(0xFF22C55E) else Color(0xFF8E8A82))
                                    )
                                    Icon(
                                        imageVector = if (dev.os == "windows") Icons.Default.Computer else Icons.Default.Smartphone,
                                        contentDescription = null,
                                        tint = DuoColors.Accent,
                                        modifier = Modifier.size(17.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = dev.deviceName,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = DuoColors.InkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = buildString {
                                                append(if (dev.os == "windows") "Windows" else "Android")
                                                if (dev.lanIp.isNotBlank()) append(" · ${dev.lanIp}")
                                                if (dev.rdpEnabled) append(" · RDP sẵn sàng")
                                                if (!dev.online) append(" · Ngoại tuyến")
                                            },
                                            fontSize = 10.5.sp,
                                            color = DuoColors.InkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (dev.os == "windows" && (dev.rdpEnabled || dev.internetPassword.isNotBlank())) {
                                    Button(
                                        onClick = { onConnectRdp(dev) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                            .duoFocusRing(CircleShape, Color.White),
                                        shape = CircleShape,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = DuoColors.Accent,
                                            contentColor = DuoColors.OnAccent
                                        )
                                    ) {
                                        Icon(Icons.Rounded.Monitor, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("RDP", fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                if (dev.tunnelUrl.isNotBlank() || dev.internetPassword.isNotBlank()) {
                                    OutlinedButton(
                                        onClick = { onConnectDuo(dev) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                            .duoFocusRing(CircleShape),
                                        shape = CircleShape
                                    ) {
                                        Icon(Icons.Default.Public, contentDescription = null, tint = DuoColors.Accent, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("DUO 4G", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                                    }
                                }
                                if (dev.lanIp.isNotBlank()) {
                                    OutlinedButton(
                                        onClick = { onConnectLan(dev) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(36.dp)
                                            .duoFocusRing(CircleShape),
                                        shape = CircleShape
                                    ) {
                                        Icon(Icons.Default.Wifi, contentDescription = null, tint = DuoColors.InkSecondary, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("LAN", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
