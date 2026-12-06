package com.motionai.app.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motionai.app.data.ProviderStatus
import com.motionai.app.data.UsageRes

private val ORDER = listOf("gemini", "groq", "huggingface", "openrouter", "cloudflare")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelSheet(
    selected: String, statuses: List<ProviderStatus>, loading: Boolean, error: String?, usage: UsageRes?,
    onSelect: (String) -> Unit, onRefresh: () -> Unit, onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("AI model", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, "Test connections") }
            }
            usage?.let {
                Text("MOTION AI credits today: ${it.remaining} of ${it.dailyLimit} left. This is the app's own limit; each provider also has its own separate free-tier quota.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
            Spacer(Modifier.height(12.dp))
            Row2("auto", "Auto", "Picks an available model automatically and falls back if one is rate-limited.", null, selected == "auto", onSelect)
            ORDER.forEach { id ->
                val s = statuses.firstOrNull { it.id == id }
                Row2(id, s?.label ?: id.replaceFirstChar { it.uppercase() }, s?.model.orEmpty(), s, selected == id, onSelect)
            }
            if (statuses.isEmpty() && !loading && error == null) Text("Tap refresh to test the connections.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
    }
}

@Composable
private fun Row2(id: String, title: String, subtitle: String, s: ProviderStatus?, selected: Boolean, onSelect: (String) -> Unit) {
    val enabled = id == "auto" || s == null || s.configured
    Column(
        Modifier.fillMaxWidth().padding(vertical = 5.dp)
            .border(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            .clickable(enabled = enabled) { onSelect(id) }.padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null, enabled = enabled)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold)
                if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (s != null) Text(
                when (s.state) { "ok" -> "● Connected"; "rate_limited" -> "◐ Rate limited"; "not_configured" -> "○ Not configured"; "error" -> "✕ Error"; else -> "…" },
                fontSize = 12.sp,
            )
        }
        if (s != null) {
            val caps = buildList { add("Text"); if (s.vision) add("Image/frames"); if (s.imageEdit) add("Image editing") }.joinToString(" · ")
            Text(caps, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 42.dp, top = 6.dp))
            Text("Video: understood through sampled frames only", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 42.dp))
            if (s.free.isNotBlank()) Text(s.free, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 42.dp))
            s.remaining?.let { Text("Provider reports: $it", fontSize = 12.sp, modifier = Modifier.padding(start = 42.dp)) }
            if (s.state == "ok") Text("Responded in ${s.latencyMs} ms", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 42.dp))
            if (s.state != "ok" && !s.detail.isNullOrBlank()) Text(s.detail.take(160), fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 42.dp))
        }
    }
}
