package com.duo.remote.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.AuthManager
import com.duo.remote.core.DiscoveredHost
import kotlinx.coroutines.launch

private data class ChannelSpec(val id: String, val label: String, val placeholder: String)

private val AUTH_CHANNELS = listOf(
    ChannelSpec("email", "Email", "you@example.com"),
    ChannelSpec("phone", "Phone", "+84901234567"),
    ChannelSpec("telegram", "Telegram", "@username or Chat ID"),
    ChannelSpec("zalo", "Zalo", "0901234567 or Zalo ID")
)

@Composable
fun AuthScreen(
    authManager: AuthManager,
    discoveredHosts: List<DiscoveredHost>,
    defaultRelayUrl: String,
    onVerified: () -> Unit,
    onSkipToLan: (() -> Unit)? = null
) {
    val scope = rememberCoroutineScope()
    val firstLanUrl = (discoveredHosts.firstOrNull { it.os == "windows" } ?: discoveredHosts.firstOrNull())
        ?.let { "http://${it.ip}:${it.port}" } ?: ""
    var serverUrl by remember(firstLanUrl, defaultRelayUrl) {
        mutableStateOf(
            when {
                defaultRelayUrl.isNotBlank() -> defaultRelayUrl
                firstLanUrl.isNotBlank() -> firstLanUrl
                else -> "http://192.168.1.42:19840"
            }
        )
    }

    var channel by remember { mutableStateOf("email") }
    var target by remember { mutableStateOf("") }
    var challengeId by remember { mutableStateOf("") }
    var otpCode by remember { mutableStateOf("") }
    var deliveryMsg by remember { mutableStateOf("") }
    var sandboxCode by remember { mutableStateOf("") }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val activeSpec = AUTH_CHANNELS.first { it.id == channel }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val metrics = computeLayoutMetrics(maxWidth, maxHeight)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = metrics.horizontalPad, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    EditorialKicker("First-Time Verification")
                    DualWeightHeadline(
                        listOf(
                            "Verify " to false,
                            "Once · " to true,
                            "Remote " to false,
                            "Anywhere" to true
                        ),
                        fontSizeSp = metrics.headlineSizeSp
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (onSkipToLan != null) {
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(DuoColors.Surface)
                                .border(1.dp, DuoColors.Hairline, CircleShape)
                                .duoInteractive(CircleShape) { onSkipToLan() }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = "← Dùng LAN / USB ngay",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = DuoColors.InkPrimary
                            )
                        }
                    }
                    EditorialIndexRule("00", "AUTH")
                }
            }

            val heroContent: @Composable () -> Unit = {
                val d = metrics.circleDiameter
                Box(
                    modifier = Modifier
                        .width(d * 1.82f)
                        .height(d * 1.44f),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .size(d)
                            .aspectRatio(1f)
                            .shadow(14.dp, CircleShape)
                            .clip(CircleShape)
                            .background(Color(0xFF080808))
                            .padding(start = 22.dp, end = 42.dp, top = 20.dp, bottom = 24.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("TRUSTED ONCE", fontSize = 9.sp, letterSpacing = 1.4.sp, color = DuoColors.Accent)
                            Text("4 Channels", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            Text(
                                "Verify via Email, Phone, Telegram, or Zalo to pair globally.",
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = Color(0xFFA29F99)
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = (-2).dp, y = (-2).dp)
                            .size(d)
                            .aspectRatio(1f)
                            .shadow(12.dp, CircleShape)
                            .clip(CircleShape)
                            .background(pearlescentLightCircleBrush())
                            .border(1.dp, Color.White, CircleShape)
                            .padding(start = 28.dp, end = 20.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("WORLDWIDE WAN", fontSize = 9.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.Accent)
                            Text("Any Network", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = DuoColors.InkPrimary)
                            Text(
                                "Works on Wi-Fi, 5G/4G, USB 0ms, or anywhere on Earth.",
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                color = DuoColors.InkSecondary
                            )
                        }
                    }
                }
            }

            val formContent: @Composable () -> Unit = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, RoundedCornerShape(20.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(11.dp)
                ) {
                    EditorialKicker("Select Verification Channel")

                    // 4 Channel Chips (D-Pad, Mouse, Touch friendly!)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        AUTH_CHANNELS.forEach { spec ->
                            val selected = channel == spec.id
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(CircleShape)
                                    .background(if (selected) DuoColors.InkPrimary else DuoColors.Canvas)
                                    .border(1.dp, if (selected) DuoColors.InkPrimary else DuoColors.Hairline, CircleShape)
                                    .duoInteractive(CircleShape) {
                                        channel = spec.id
                                        challengeId = ""
                                        otpCode = ""
                                        sandboxCode = ""
                                        deliveryMsg = ""
                                        errorMsg = null
                                    }
                                    .padding(vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = spec.label,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) DuoColors.Surface else DuoColors.InkPrimary
                                )
                            }
                        }
                    }

                    // Auth Server (Cloud Relay or LAN PC)
                    OutlinedTextField(
                        value = serverUrl,
                        onValueChange = { serverUrl = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Cloud Relay or Host URL", fontSize = 11.5.sp) },
                        shape = RoundedCornerShape(12.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = DuoColors.InkPrimary,
                            unfocusedBorderColor = DuoColors.Hairline
                        )
                    )

                    // Target input + Request OTP button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = target,
                            onValueChange = { target = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            placeholder = { Text(activeSpec.placeholder, fontSize = 12.sp) },
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = DuoColors.InkPrimary,
                                unfocusedBorderColor = DuoColors.Hairline
                            )
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    busy = true
                                    errorMsg = null
                                    deliveryMsg = ""
                                    sandboxCode = ""
                                    val res = authManager.requestOtp(serverUrl, channel, target)
                                    busy = false
                                    if (!res.ok) {
                                        errorMsg = res.error
                                    } else {
                                        challengeId = res.challengeId
                                        deliveryMsg = res.message
                                        sandboxCode = res.sandboxCode
                                    }
                                }
                            },
                            enabled = !busy && target.isNotBlank(),
                            modifier = Modifier.height(50.dp),
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = DuoColors.InkPrimary)
                        ) {
                            Text(if (busy) "..." else "Send OTP", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    if (deliveryMsg.isNotBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(DuoColors.Canvas)
                                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(12.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(deliveryMsg, fontSize = 11.5.sp, color = DuoColors.InkPrimary)
                            if (sandboxCode.isNotBlank()) {
                                Row(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(DuoColors.Surface)
                                        .border(1.dp, DuoColors.Accent, CircleShape)
                                        .duoInteractive(CircleShape) { otpCode = sandboxCode }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "OTP: $sandboxCode (Tap to fill)",
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = DuoColors.Accent
                                    )
                                }
                            }
                        }
                    }

                    if (challengeId.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = otpCode,
                                onValueChange = { otpCode = it.filter(Char::isDigit).take(6) },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                placeholder = { Text("6-digit OTP code", fontSize = 12.sp) },
                                shape = RoundedCornerShape(12.dp)
                            )
                            Button(
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        errorMsg = null
                                        val res = authManager.verifyOtp(serverUrl, challengeId, otpCode)
                                        busy = false
                                        if (res.ok) onVerified() else errorMsg = res.error
                                    }
                                },
                                enabled = !busy && otpCode.length == 6,
                                modifier = Modifier.height(50.dp),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(containerColor = DuoColors.Accent, contentColor = DuoColors.OnAccent)
                            ) {
                                Text("Verify", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = DuoColors.OnAccent)
                            }
                        }
                    }

                    if (errorMsg != null) {
                        Text(errorMsg!!, fontSize = 11.5.sp, color = Color(0xFFB73A2B))
                    }
                }
            }

            if (metrics.isWide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) { heroContent() }
                    Box(modifier = Modifier.weight(1.1f)) { formContent() }
                }
            } else {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { heroContent() }
                formContent()
            }
        }
    }
}
