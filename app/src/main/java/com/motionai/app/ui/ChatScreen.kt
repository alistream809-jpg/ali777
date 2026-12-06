package com.motionai.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.motionai.app.data.Attachment
import com.motionai.app.data.Chat
import com.motionai.app.data.Message
import com.motionai.app.vm.ChatViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(vm: ChatViewModel, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val messages by vm.messages.collectAsState()
    val chats by vm.chats.collectAsState()
    val currentId by vm.currentChatId.collectAsState()
    val pending by vm.pending.collectAsState()
    val busy by vm.busy.collectAsState()
    val model by vm.model.collectAsState()
    val statuses by vm.statuses.collectAsState()
    val statusLoading by vm.statusLoading.collectAsState()
    val statusError by vm.statusError.collectAsState()
    val usage by vm.usage.collectAsState()

    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var showModels by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Attachment?>(null) }
    var text by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) { vm.toast.collect { snack.showSnackbar(it) } }
    LaunchedEffect(messages.size, busy) { if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { vm.addMedia(it) }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = MaterialTheme.colorScheme.surface) {
                HistoryPanel(chats, currentId,
                    onNew = { vm.newChat(); scope.launch { drawer.close() } },
                    onOpen = { vm.openChat(it); scope.launch { drawer.close() } },
                    onRename = vm::renameChat, onDelete = vm::deleteChat,
                    onSettings = { scope.launch { drawer.close() }; onSettings() })
            }
        },
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(snack) },
            topBar = {
                Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Default.Menu, "History") }
                    Column(Modifier.weight(1f).clickable { showModels = true; vm.refreshStatus() }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("MOTION AI", fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (model == "auto") "Auto" else statuses.firstOrNull { it.id == model }?.label ?: model.replaceFirstChar { it.uppercase() },
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Icon(Icons.Default.ExpandMore, null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    IconButton(onClick = vm::newChat) { Icon(Icons.Default.Add, "New conversation") }
                }
            },
            bottomBar = {
                Composer(text, { text = it }, pending, busy != null,
                    onAttach = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                    onRemove = vm::removePending,
                    onSend = { vm.send(text); text = "" },
                    onStop = vm::cancelWork)
            },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                if (messages.isEmpty() && busy == null) Welcome()
                else LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(messages, key = { it.id }) { m -> MessageItem(m, busy, onOpen = { preview = it }) }
                    item { Spacer(Modifier.height(4.dp)) }
                }
            }
        }
    }

    preview?.let { a -> MediaPreviewDialog(a, onClose = { preview = null }, onSave = { vm.saveToGallery(a) }) }
    if (showModels) ModelSheet(model, statuses, statusLoading, statusError, usage,
        onSelect = { vm.setModel(it) }, onRefresh = { vm.refreshStatus() }, onDismiss = { showModels = false })
}

@Composable
private fun Welcome() {
    Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text("What should we edit?", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(10.dp))
        Text("Attach a photo or video, describe the result you want, and MOTION AI edits it for you. Keep chatting to refine it.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp)
    }
}

@Composable
private fun MessageItem(m: Message, busy: com.motionai.app.vm.Busy?, onOpen: (Attachment) -> Unit) {
    val isUser = m.role == "user"
    val processing = m.status == "processing"
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (isUser) Alignment.End else Alignment.Start) {
        if (!isUser) Text(m.model?.let { "MOTION AI · $it" } ?: "MOTION AI", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
        if (m.attachments.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                val w = if (m.attachments.size == 1) 240.dp else 120.dp
                m.attachments.take(4).forEach { a -> AttachmentCard(a, w, onClick = { onOpen(a) }) }
            }
        }
        if (processing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Dots(); Spacer(Modifier.width(10.dp))
                Text(busy?.text ?: "Working…", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            busy?.progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.padding(top = 8.dp).width(200.dp)) }
        } else if (m.text.isNotBlank()) {
            val failed = m.status == "failed"
            if (isUser) Text(m.text, modifier = Modifier.clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 14.dp, vertical = 10.dp))
            else Text(m.text, color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground, lineHeight = 22.sp)
        }
    }
}

@Composable
private fun Dots() {
    val t = rememberInfiniteTransition(label = "dots")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(3) { i ->
            val a by t.animateFloat(0.2f, 1f, infiniteRepeatable(tween(600, delayMillis = i * 150), RepeatMode.Reverse), label = "d$i")
            Box(Modifier.size(7.dp).alpha(a).clip(CircleShape).background(MaterialTheme.colorScheme.onBackground))
        }
    }
}

@Composable
private fun Composer(
    text: String, onText: (String) -> Unit, pending: List<com.motionai.app.vm.Pending>, busy: Boolean,
    onAttach: () -> Unit, onRemove: (String) -> Unit, onSend: () -> Unit, onStop: () -> Unit,
) {
    val importing = pending.any { it.att == null && it.error == null }
    val canSend = !busy && !importing && (text.isNotBlank() || pending.any { it.att != null })
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).navigationBarsPadding().imePadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (pending.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                items(pending, key = { it.id }) { p ->
                    if (p.att != null) AttachmentCard(p.att, 96.dp, onClick = {}, onRemove = { onRemove(p.id) })
                    else Box(Modifier.size(96.dp).clip(RoundedCornerShape(16.dp)).border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                        if (p.error != null) Text(p.error, color = MaterialTheme.colorScheme.error, fontSize = 10.sp, modifier = Modifier.padding(6.dp))
                        else CircularProgressIndicator(progress = { p.progress }, modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                        IconButton(onClick = { onRemove(p.id) }, modifier = Modifier.align(Alignment.TopEnd).size(28.dp)) { Icon(Icons.Default.Close, "Cancel", modifier = Modifier.size(14.dp)) }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outline), RoundedCornerShape(26.dp)).padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            IconButton(onClick = onAttach, enabled = !busy) { Icon(Icons.Default.AddPhotoAlternate, "Attach from gallery") }
            TextField(
                text, onText, placeholder = { Text("Describe the edit you want…") }, maxLines = 6, modifier = Modifier.weight(1f),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent, unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                ),
            )
            if (busy) FilledIconButton(onClick = onStop, modifier = Modifier.padding(bottom = 2.dp)) { Icon(Icons.Default.Stop, "Stop") }
            else FilledIconButton(onClick = onSend, enabled = canSend, modifier = Modifier.padding(bottom = 2.dp)) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
    }
}

@Composable
private fun HistoryPanel(
    chats: List<Chat>, currentId: String?, onNew: () -> Unit, onOpen: (String) -> Unit,
    onRename: (String, String) -> Unit, onDelete: (String) -> Unit, onSettings: () -> Unit,
) {
    var renaming by remember { mutableStateOf<Chat?>(null) }
    var deleting by remember { mutableStateOf<Chat?>(null) }
    var name by remember { mutableStateOf("") }
    Column(Modifier.fillMaxHeight().width(320.dp).statusBarsPadding().navigationBarsPadding().padding(12.dp)) {
        Text("MOTION AI", fontWeight = FontWeight.Bold, fontSize = 20.sp, letterSpacing = 2.sp, modifier = Modifier.padding(8.dp))
        OutlinedButton(onClick = onNew, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("New conversation") }
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f)) {
            items(chats, key = { it.id }) { c ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (c.id == currentId) MaterialTheme.colorScheme.surfaceVariant else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { onOpen(c.id) }.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(c.title, maxLines = 1, modifier = Modifier.weight(1f))
                    IconButton(onClick = { name = c.title; renaming = c }) { Icon(Icons.Default.Edit, "Rename", modifier = Modifier.size(18.dp)) }
                    IconButton(onClick = { deleting = c }) { Icon(Icons.Default.Delete, "Delete", modifier = Modifier.size(18.dp)) }
                }
            }
        }
        TextButton(onClick = onSettings, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Settings, null); Spacer(Modifier.width(8.dp)); Text("Settings", modifier = Modifier.weight(1f)) }
    }
    renaming?.let { c ->
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text("Rename conversation") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { TextButton(onClick = { onRename(c.id, name); renaming = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } })
    }
    deleting?.let { c ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete conversation?") },
            text = { Text("\"${c.title}\" and its attachments stored on this device will be permanently deleted.") },
            confirmButton = { TextButton(onClick = { onDelete(c.id); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } })
    }
}
