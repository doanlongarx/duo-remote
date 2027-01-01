package com.duo.remote.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.duo.remote.ui.DuoColors
import com.duo.remote.ui.duoFocusRing
import com.duo.remote.ui.duoInteractive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

data class NetworkSpeedSnapshot(
    val downloadMbps: Double = 0.0,
    val uploadMbps: Double = 0.0,
    val pingMs: Int = 0,
    val jitterMs: Double = 0.0,
    val packetLossPct: Double = 0.0,
    val rssiDbm: Int? = null,
    val snrDb: Int? = null,
    val linkType: String = "Đang kiểm tra...",
    val score: Float = 0f,
    val ratingTier: Int = 0, // 0: Rất kém, 1: Kém, 2: Trung bình, 3: Tốt, 4: Rất tốt
    val ratingLabel: String = "Chưa đo",
    val testing: Boolean = false,
    val testedAtMs: Long = 0L
)

private val SPEED_DOT_PALETTE = listOf(
    Color(0xFF7A7770), // Rất kém (Xám)
    Color(0xFF988473), // Kém
    Color(0xFFB87852), // Trung bình
    Color(0xFFCF6936), // Tốt
    Color(0xFFD95D24)  // Rất tốt (Cam DUO)
)

private val SPEED_TIER_LABELS = listOf("Rất kém", "Kém", "Trung bình", "Tốt", "Rất tốt")

fun speedColorForScore(score: Float): Color {
    val s = score.coerceIn(0f, 1f)
    return lerp(Color(0xFF7A7770), DuoColors.Accent, s)
}

object NetworkSpeedMonitor {
    private val http = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(6000, TimeUnit.MILLISECONDS)
        .writeTimeout(6000, TimeUnit.MILLISECONDS)
        .build()

    @Suppress("DEPRECATION")
    private fun inspectRfLink(context: Context): Triple<String, Int?, Int?> {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val isEth = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        val isCell = caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true

        if (isWifi) {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val rssi = runCatching { wm?.connectionInfo?.rssi }.getOrNull()
                ?.takeIf { it in -120..-15 }
            val snr = rssi?.let { (it - (-95)).coerceIn(0, 60) }
            return Triple("Wi-Fi", rssi, snr)
        }
        if (isEth) return Triple("Ethernet / LAN", -45, 50)
        if (isCell) return Triple("4G / 5G", -78, 20)
        return Triple("Offline / Nội bộ", null, null)
    }

    /**
     * Zero-traffic local RF / link-type inspection (<1ms, no HTTP download/upload).
     * Used at startup and periodic background refresh so DUO never spikes bandwidth or CPU.
     */
    suspend fun inspectQuickLink(context: Context): NetworkSpeedSnapshot = withContext(Dispatchers.IO) {
        val (linkType, rssiDbm, snrDb) = inspectRfLink(context)
        val rfScore = when {
            linkType == "Ethernet / LAN" -> 0.92f
            rssiDbm != null -> ((rssiDbm + 90.0) / 40.0).coerceIn(0.15, 0.95).toFloat()
            linkType == "4G / 5G" -> 0.65f
            else -> 0.25f
        }
        val tier = when {
            rfScore < 0.20f -> 0
            rfScore < 0.40f -> 1
            rfScore < 0.60f -> 2
            rfScore < 0.80f -> 3
            else -> 4
        }
        NetworkSpeedSnapshot(
            rssiDbm = rssiDbm,
            snrDb = snrDb,
            linkType = linkType,
            score = rfScore,
            ratingTier = tier,
            ratingLabel = SPEED_TIER_LABELS[tier],
            testing = false,
            testedAtMs = 0L
        )
    }

    suspend fun runFullTest(context: Context): NetworkSpeedSnapshot = withContext(Dispatchers.IO) {
        val (linkType, rssiDbm, snrDb) = inspectRfLink(context)

        // 1. Ping + Jitter + Packet Loss across 6 probes
        val probeUrls = listOf(
            "https://speed.cloudflare.com/__down?bytes=0",
            "https://www.google.com/generate_204"
        )
        val rtts = mutableListOf<Double>()
        var fails = 0
        for (i in 0 until 6) {
            val url = probeUrls[i % probeUrls.size]
            val t0 = System.nanoTime()
            val ok = runCatching {
                val req = Request.Builder().url(url).head().build()
                http.newCall(req).execute().use { resp -> resp.isSuccessful || resp.code in 200..399 }
            }.getOrDefault(false)
            val dtMs = (System.nanoTime() - t0) / 1_000_000.0
            if (ok && dtMs < 3500.0) {
                rtts.add(dtMs)
            } else {
                fails++
            }
        }
        val lossPct = (fails * 100.0) / 6.0
        val sortedRtts = rtts.sorted()
        val pingMs = if (sortedRtts.isNotEmpty()) sortedRtts[sortedRtts.size / 2].roundToInt() else 999
        val jitterMs = if (rtts.size >= 2) {
            var diffSum = 0.0
            for (i in 1 until rtts.size) diffSum += abs(rtts[i] - rtts[i - 1])
            diffSum / (rtts.size - 1)
        } else 0.0

        // 2. Download Mbps (~2 MB chunk)
        var dlMbps = 0.0
        val dlUrls = listOf(
            "https://speed.cloudflare.com/__down?bytes=2000000",
            "https://raw.githubusercontent.com/doanlongarx/duo-remote/main/README.md"
        )
        for (dlUrl in dlUrls) {
            val measured = runCatching {
                val t0 = System.nanoTime()
                val req = Request.Builder().url(dlUrl).get().build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use 0.0
                    val bytes = resp.body?.bytes()?.size ?: 0
                    val sec = ((System.nanoTime() - t0) / 1_000_000_000.0).coerceAtLeast(0.02)
                    if (bytes > 1024) (bytes * 8.0) / (sec * 1_000_000.0) else 0.0
                }
            }.getOrDefault(0.0)
            if (measured > 0.01) {
                dlMbps = measured
                break
            }
        }

        // 3. Upload Mbps (~512 KB chunk)
        val payload = ByteArray(512 * 1024) { (it and 0x7F).toByte() }
        val ulMbps = runCatching {
            val t0 = System.nanoTime()
            val body = payload.toRequestBody("application/octet-stream".toMediaType())
            val req = Request.Builder().url("https://speed.cloudflare.com/__up").post(body).build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) 0.0
                else {
                    val sec = ((System.nanoTime() - t0) / 1_000_000_000.0).coerceAtLeast(0.02)
                    (payload.size * 8.0) / (sec * 1_000_000.0)
                }
            }
        }.getOrDefault(0.0)

        // 4. Composite Score (0f = Worst/Gray -> 1f = Best/Orange)
        val score = if (rtts.isEmpty() && dlMbps <= 0.01) {
            0f
        } else {
            val dlScore = (dlMbps / 80.0).coerceIn(0.0, 1.0)
            val ulScore = if (ulMbps > 0.0) (ulMbps / 40.0).coerceIn(0.0, 1.0) else (dlScore * 0.5)
            val pingScore = (1.0 - (pingMs - 15.0) / 150.0).coerceIn(0.0, 1.0)
            val stabScore = (1.0 - jitterMs / 45.0).coerceIn(0.0, 1.0) * (1.0 - lossPct / 15.0).coerceIn(0.0, 1.0)
            val rfScore = rssiDbm?.let { ((it + 90.0) / 40.0).coerceIn(0.0, 1.0) } ?: 0.85
            (dlScore * 0.35 + ulScore * 0.20 + pingScore * 0.20 + stabScore * 0.15 + rfScore * 0.10)
                .toFloat().coerceIn(0f, 1f)
        }

        val tier = when {
            score < 0.20f -> 0
            score < 0.40f -> 1
            score < 0.60f -> 2
            score < 0.80f -> 3
            else -> 4
        }

        NetworkSpeedSnapshot(
            downloadMbps = dlMbps,
            uploadMbps = ulMbps,
            pingMs = if (rtts.isEmpty()) 0 else pingMs,
            jitterMs = jitterMs,
            packetLossPct = lossPct,
            rssiDbm = rssiDbm,
            snrDb = snrDb,
            linkType = linkType,
            score = score,
            ratingTier = tier,
            ratingLabel = SPEED_TIER_LABELS[tier],
            testing = false,
            testedAtMs = System.currentTimeMillis()
        )
    }
}

@Composable
fun NetworkSpeedDialog(
    snapshot: NetworkSpeedSnapshot,
    onRetest: () -> Unit,
    onDismiss: () -> Unit
) {
    val activeColor = speedColorForScore(snapshot.score)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(DuoColors.Canvas)
                .border(1.dp, DuoColors.Hairline, RoundedCornerShape(24.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.Speed, contentDescription = null, tint = activeColor, modifier = Modifier.size(20.dp))
                    Column {
                        Text("Kiểm tra tốc độ mạng", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = DuoColors.InkPrimary)
                        Text(snapshot.linkType, fontSize = 11.sp, color = DuoColors.InkSecondary)
                    }
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Đóng", tint = DuoColors.InkPrimary, modifier = Modifier.size(15.dp))
                }
            }

            // Quality Scale Dots (Xám -> Cam)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(DuoColors.Surface)
                    .border(1.5.dp, activeColor, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "CHẤT LƯỢNG MẠNG",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = DuoColors.InkMuted,
                        letterSpacing = 0.8.sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(activeColor)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = if (snapshot.testing) "Đang đo..." else snapshot.ratingLabel,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                            color = Color(0xFF0A0A0A)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    SPEED_TIER_LABELS.forEachIndexed { idx, label ->
                        val reached = idx <= snapshot.ratingTier && !snapshot.testing
                        val dotCol = if (reached) SPEED_DOT_PALETTE[idx] else Color(0xFF44413C)
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier.size(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(if (idx == snapshot.ratingTier && !snapshot.testing) 15.dp else 11.dp)
                                        .clip(CircleShape)
                                        .background(dotCol)
                                )
                            }
                            Text(
                                text = label,
                                fontSize = 9.sp,
                                lineHeight = 11.sp,
                                maxLines = 2,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                fontWeight = if (idx == snapshot.ratingTier && !snapshot.testing) FontWeight.Bold else FontWeight.Medium,
                                color = if (idx == snapshot.ratingTier && !snapshot.testing) activeColor else DuoColors.InkSecondary
                            )
                        }
                    }
                }
            }

            // Metrics Grid: Download / Upload / Ping / Jitter / Packet Loss / RSSI / SNR
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SpeedMetricCard(Modifier.weight(1f), "Download", String.format(Locale.US, "%.1f Mbps", snapshot.downloadMbps), activeColor)
                SpeedMetricCard(Modifier.weight(1f), "Upload", String.format(Locale.US, "%.1f Mbps", snapshot.uploadMbps), activeColor)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SpeedMetricCard(Modifier.weight(1f), "Ping", "${snapshot.pingMs} ms", DuoColors.InkPrimary)
                SpeedMetricCard(Modifier.weight(1f), "Jitter", String.format(Locale.US, "%.1f ms", snapshot.jitterMs), DuoColors.InkPrimary)
                SpeedMetricCard(Modifier.weight(1f), "Mất gói", String.format(Locale.US, "%.1f%%", snapshot.packetLossPct), DuoColors.InkPrimary)
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SpeedMetricCard(Modifier.weight(1f), "RSSI (dBm)", snapshot.rssiDbm?.let { "$it dBm" } ?: "LAN / N/A", DuoColors.InkPrimary)
                SpeedMetricCard(Modifier.weight(1f), "SNR (dB)", snapshot.snrDb?.let { "$it dB" } ?: "LAN / N/A", DuoColors.InkPrimary)
            }

            Button(
                onClick = onRetest,
                enabled = !snapshot.testing,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .duoFocusRing(CircleShape),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (snapshot.testing) DuoColors.Subtle else DuoColors.Accent,
                    contentColor = if (snapshot.testing) DuoColors.InkPrimary else DuoColors.OnAccent
                )
            ) {
                Icon(
                    Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = if (snapshot.testing) DuoColors.InkPrimary else DuoColors.OnAccent
                )
                androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                Text(
                    text = if (snapshot.testing) "Đang kiểm tra tốc độ..." else "Kiểm tra lại tốc độ",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    color = if (snapshot.testing) DuoColors.InkPrimary else DuoColors.OnAccent
                )
            }
        }
    }
}

@Composable
private fun SpeedMetricCard(
    modifier: Modifier,
    label: String,
    value: String,
    accentColor: Color
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(DuoColors.Surface)
            .border(1.dp, DuoColors.Hairline, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(label, fontSize = 10.sp, color = DuoColors.InkSecondary, fontWeight = FontWeight.Medium, maxLines = 1, softWrap = false)
        Text(value, fontSize = 13.5.sp, color = accentColor, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}
