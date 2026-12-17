package com.duo.remote.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duo.remote.core.DuoAndroidStrings
import com.duo.remote.core.DuoLogEntry
import com.duo.remote.core.DuoLogger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LogsScreen(
    strings: DuoAndroidStrings,
    entries: List<DuoLogEntry>
) {
    val context = LocalContext.current
    var selectedCategory by remember { mutableStateOf("all") }
    var errorsOnly by remember { mutableStateOf(false) }
    var copiedBanner by remember { mutableStateOf(false) }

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                EditorialKicker("LIVE DIAGNOSTICS · PORT 19840/API/LOGS")
                Text(
                    text = "${strings.navLogs} (${filtered.size})",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = DuoColors.InkPrimary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(13.dp))
                    Text(if (copiedBanner) "Copied" else "Copy", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(DuoColors.Surface)
                        .border(1.dp, DuoColors.Hairline, CircleShape)
                        .duoInteractive(CircleShape) {
                            DuoLogger.clear()
                            copiedBanner = false
                        }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(14.dp))
                    Text("Clear", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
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
}

@Composable
private fun LogFilterChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) DuoColors.InkPrimary else DuoColors.Surface)
            .border(1.dp, if (active) DuoColors.InkPrimary else DuoColors.Hairline, CircleShape)
            .duoInteractive(CircleShape) { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (active) Color.White else DuoColors.InkSecondary
        )
    }
}
