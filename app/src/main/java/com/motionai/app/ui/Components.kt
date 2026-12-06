@file:Suppress("UnsafeOptInUsageError")

package com.motionai.app.ui

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import com.motionai.app.data.Attachment
import com.motionai.app.data.MediaUtils
import java.io.File

@Composable
fun AttachmentCard(att: Attachment, width: Dp, onClick: () -> Unit, onRemove: (() -> Unit)? = null, progress: Float? = null) {
    val ratio = if (att.width > 0 && att.height > 0) (att.width.toFloat() / att.height).coerceIn(0.5f, 1.8f) else 1f
    Box(
        Modifier.width(width).aspectRatio(ratio).clip(RoundedCornerShape(16.dp))
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick),
    ) {
        AsyncImage(model = File(att.thumbPath ?: att.path), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (att.isVideo) {
            Box(Modifier.align(Alignment.Center).size(40.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.PlayArrow, null, tint = Color.White)
            }
        }
        val label = buildString {
            if (att.isVideo) append(MediaUtils.fmtDuration(att.durationMs)).append(" · ")
            append(MediaUtils.fmtSize(att.sizeBytes))
        }
        Text(label, color = Color.White, fontSize = 11.sp, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 2.dp))
        if (onRemove != null) {
            IconButton(onClick = onRemove, modifier = Modifier.align(Alignment.TopEnd).size(28.dp).padding(4.dp).clip(CircleShape).background(Color(0xAA000000))) {
                Icon(Icons.Default.Close, "Remove", tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
        if (progress != null && progress < 1f) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth())
        }
    }
}

@Composable
fun VideoPlayer(path: String, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val player = remember(path) { ExoPlayer.Builder(ctx).build().apply { setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path)))); prepare() } }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(factory = { PlayerView(it).apply { this.player = player; useController = true } }, modifier = modifier)
}

@Composable
fun MediaPreviewDialog(att: Attachment, onClose: () -> Unit, onSave: () -> Unit) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (att.isVideo) VideoPlayer(att.path, Modifier.fillMaxSize().systemBarsPadding().padding(top = 48.dp))
            else AsyncImage(model = File(att.path), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().systemBarsPadding().padding(top = 48.dp))
            Row(Modifier.fillMaxWidth().systemBarsPadding().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
                if (att.role == "output") IconButton(onClick = onSave) { Icon(Icons.Default.SaveAlt, "Save to gallery", tint = Color.White) }
            }
        }
    }
}
