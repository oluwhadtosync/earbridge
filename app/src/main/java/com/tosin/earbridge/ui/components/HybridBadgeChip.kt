package com.tosin.earbridge.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tosin.earbridge.data.model.HybridSource
import com.tosin.earbridge.ui.theme.CloudBlue
import com.tosin.earbridge.ui.theme.CloudBlueContainer
import com.tosin.earbridge.ui.theme.NanoGreen
import com.tosin.earbridge.ui.theme.NanoGreenContainer
import com.tosin.earbridge.ui.theme.OfflineAmber
import com.tosin.earbridge.ui.theme.OfflineAmberContainer

@Composable
fun HybridBadgeChip(
    source: HybridSource,
    latencyMs: Long,
    routeReason: String,
    isOffline: Boolean,
    modifier: Modifier = Modifier
) {
    var showDialog by remember { mutableStateOf(false) }

    val (bg, textColor, icon) = when {
        isOffline -> Triple(OfflineAmberContainer, OfflineAmber, Icons.Default.CloudOff)
        source == HybridSource.ON_DEVICE -> Triple(NanoGreenContainer, NanoGreen, Icons.Default.Memory)
        else -> Triple(CloudBlueContainer, CloudBlue, Icons.Default.Cloud)
    }

    val label = when {
        isOffline -> "Offline · Nano · ${latencyMs}ms"
        routeReason.contains("kept private", ignoreCase = true) ->
            "On-device · kept private · ${latencyMs}ms"
        routeReason.contains("redacted on-device", ignoreCase = true) ->
            "Cloud · redacted on-device · ${latencyMs}ms"
        routeReason.contains("Gemini Nano not supported", ignoreCase = true) || routeReason.contains("Nano unavailable", ignoreCase = true) ->
            "Cloud · fallback: Nano unavailable · ${latencyMs}ms"
        routeReason.contains("Nano downloading", ignoreCase = true) ->
            "Cloud · fallback: Nano downloading · ${latencyMs}ms"
        routeReason.contains("low-resource", ignoreCase = true) ->
            "Cloud · low-resource language · ${latencyMs}ms"
        routeReason.contains("language not supported on-device", ignoreCase = true) ->
            "Cloud · fallback: language not on-device · ${latencyMs}ms"
        routeReason.contains("recovered via Cloud fallback", ignoreCase = true) ->
            "Cloud · fallback: recovered · ${latencyMs}ms"
        source == HybridSource.ON_DEVICE ->
            "On-device · Nano · private · ${latencyMs}ms"
        else ->
            "Cloud · Gemini · ${latencyMs}ms"
    }

    Surface(
        color = bg,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.clickable { showDialog = true }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(12.dp)
            )
            Text(
                text = " $label",
                color = textColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            icon = {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = {
                Text(text = "Hybrid Inference Details")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Engine: ${if (source == HybridSource.ON_DEVICE) "Gemini Nano (On-Device via AICore)" else "Cloud Gemini (Firebase AI Logic)"}",
                        fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Latency: ${latencyMs} ms",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Network: ${if (isOffline) "Offline" else "Connected"}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Smart Router Decision:",
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = routeReason.ifBlank { "Smart routing policy evaluated language pair and hardware availability." },
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text("OK")
                }
            }
        )
    }
}
