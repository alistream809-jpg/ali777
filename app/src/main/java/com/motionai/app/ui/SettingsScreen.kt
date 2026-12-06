package com.motionai.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.firebase.auth.FirebaseAuth
import com.motionai.app.data.LANGUAGES
import com.motionai.app.vm.ChatViewModel

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(vm: ChatViewModel, onBack: () -> Unit, onSignOut: () -> Unit) {
    val ctx = LocalContext.current
    val user = FirebaseAuth.getInstance().currentUser
    val model by vm.model.collectAsState()
    val theme by vm.theme.collectAsState()
    val lang by vm.language.collectAsState()
    val sendFrames by vm.sendFrames.collectAsState()
    val usage by vm.usage.collectAsState()
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { vm.refreshUsage() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { TopAppBar(title = { Text("Settings") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            item {
                Section("Account") {
                    Text(user?.displayName ?: "MOTION AI user", fontWeight = FontWeight.SemiBold)
                    Text(user?.email ?: "No email", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val providers = user?.providerData?.map { it.providerId }?.filter { it != "firebase" }.orEmpty()
                    Text("Sign-in method: " + providers.joinToString { if (it == "google.com") "Google" else if (it == "password") "Email & password" else it },
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (user?.providerData?.any { it.providerId == "password" } == true) Text(if (user.isEmailVerified) "Email verified" else "Email not verified yet", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Section("AI model preference") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("auto" to "Auto", "gemini" to "Gemini", "groq" to "Groq", "huggingface" to "Hugging Face", "openrouter" to "OpenRouter", "cloudflare" to "Cloudflare").forEach { (id, label) ->
                            FilterChip(selected = model == id, onClick = { vm.setModel(id) }, label = { Text(label) })
                        }
                    }
                    Text("Connection status for each model is shown in the model picker at the top of the chat.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Section("Usage and credits") {
                    val u = usage
                    if (u == null) Text("Loading…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else {
                        Text("${u.remaining} of ${u.dailyLimit} credits left today", fontWeight = FontWeight.SemiBold)
                        LinearProgressIndicator(progress = { if (u.dailyLimit > 0) u.used.toFloat() / u.dailyLimit else 0f }, modifier = Modifier.fillMaxWidth())
                        u.history.forEach { Text("${it.day}: ${it.used} credits used", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    Text("A chat message costs 1 credit (2 with image/video frames); an AI photo generation costs 5. Credits reset daily at 00:00 UTC. They are MOTION AI's own limit and are separate from each AI provider's free-tier quota, which can run out first.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Section("Privacy") {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Send sampled frames to AI")
                            Text("Lets the AI actually see your photo/video. Off = the AI only reads your text and cannot see the media.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(sendFrames, vm::setSendFrames)
                    }
                    Text("Your original media and edited results stay on this device. Only a few small JPEG frames (and, for AI photo generation, one downscaled photo) are sent through the MOTION AI backend to the selected provider. Conversation text is stored in your private Firestore space.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Section("Assistant language") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LANGUAGES.forEach { (code, label) -> FilterChip(selected = lang == code, onClick = { vm.setLanguage(code) }, label = { Text(label) }) }
                    }
                    Text("The AI answers in this language. The app's own interface is currently English only.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item {
                Section("Theme") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("system" to "System", "light" to "Light", "dark" to "Dark").forEach { (id, label) ->
                            FilterChip(selected = theme == id, onClick = { vm.setTheme(id) }, label = { Text(label) })
                        }
                    }
                }
            }
            item {
                Section("Help and support") {
                    Text("• Attach a photo/video with the gallery button, then describe the edit.\n• Say \"make it darker\" or \"create a 9:16 version\" to refine the last result.\n• Open an edited video to preview it and save it to your gallery.\n• The AI cannot add transitions between clips, stabilize, remove objects or detect the real beat of the music.", fontSize = 13.sp)
                    TextButton(onClick = { ctx.startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).putExtra(Intent.EXTRA_SUBJECT, "MOTION AI support")) }) { Text("Contact support by email") }
                }
            }
            item {
                OutlinedButton(onClick = onSignOut, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)) { Text("Log out") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete account") }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false }, title = { Text("Delete account?") },
        text = { Text("This permanently deletes your account, all conversations and all media stored by MOTION AI on this device. If your login is old, you may be asked to sign in again first.") },
        confirmButton = { TextButton(onClick = { confirmDelete = false; vm.deleteAccount(onSignOut) }) { Text("Delete everything") } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title.uppercase(), fontSize = 12.sp, letterSpacing = 1.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold)
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}
