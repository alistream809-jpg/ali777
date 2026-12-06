package com.motionai.app.vm

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.auth.FirebaseAuth
import com.motionai.app.data.*
import com.motionai.app.editor.ImageEditor
import com.motionai.app.editor.VideoEditor
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.util.UUID

data class Pending(val id: String, val uri: Uri, val att: Attachment? = null, val progress: Float = 0f, val error: String? = null)
data class Busy(val text: String, val progress: Float? = null)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app.applicationContext
    private val uid = FirebaseAuth.getInstance().currentUser?.uid ?: ""
    private val repo = ChatRepo()
    private val api = BackendApi()
    val prefs = Prefs(ctx)

    val chats = MutableStateFlow<List<Chat>>(emptyList())
    val currentChatId = MutableStateFlow<String?>(null)
    val messages = MutableStateFlow<List<Message>>(emptyList())
    val pending = MutableStateFlow<List<Pending>>(emptyList())
    val busy = MutableStateFlow<Busy?>(null)
    val statuses = MutableStateFlow<List<ProviderStatus>>(emptyList())
    val statusLoading = MutableStateFlow(false)
    val statusError = MutableStateFlow<String?>(null)
    val usage = MutableStateFlow<UsageRes?>(null)
    val toast = MutableSharedFlow<String>(extraBufferCapacity = 8)

    val model = prefs.model.stateIn(viewModelScope, SharingStarted.Eagerly, "auto")
    val theme = prefs.theme.stateIn(viewModelScope, SharingStarted.Eagerly, "system")
    val language = prefs.language.stateIn(viewModelScope, SharingStarted.Eagerly, "en")
    val sendFrames = prefs.sendFrames.stateIn(viewModelScope, SharingStarted.Eagerly, true)

    private val importJobs = mutableMapOf<String, Job>()
    private var workJob: Job? = null
    private var staleChecked = mutableSetOf<String>()

    init {
        viewModelScope.launch { repo.chatsFlow(uid).collect { chats.value = it } }
        viewModelScope.launch {
            currentChatId.flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repo.messagesFlow(uid, id) }
                .collect { list -> messages.value = list; markInterrupted(list) }
        }
    }

    /** A message still "processing" with no running job means the app was closed mid-edit. */
    private fun markInterrupted(list: List<Message>) {
        val chatId = currentChatId.value ?: return
        if (workJob?.isActive == true) return
        list.filter { it.status == "processing" && staleChecked.add(it.id) }.forEach {
            viewModelScope.launch {
                runCatching { repo.updateMessage(uid, chatId, it.copy(status = "failed", text = "Processing was interrupted. Send your request again.")) }
            }
        }
    }

    fun newChat() { currentChatId.value = null; pending.value = emptyList() }
    fun openChat(id: String) { currentChatId.value = id; pending.value = emptyList() }

    fun renameChat(id: String, title: String) = viewModelScope.launch {
        if (title.isNotBlank()) runCatching { repo.rename(uid, id, title.trim().take(60)) }.onFailure { toast.tryEmit("Rename failed") }
    }

    fun deleteChat(id: String) = viewModelScope.launch {
        runCatching {
            repo.messagesOnce(uid, id).flatMap { it.attachments }.forEach { a -> File(a.path).delete(); a.thumbPath?.let { File(it).delete() } }
            repo.deleteChat(uid, id)
        }.onFailure { toast.tryEmit("Could not delete the conversation") }
        if (currentChatId.value == id) newChat()
    }

    // ----- attachments -----
    fun addMedia(uris: List<Uri>) {
        uris.forEach { uri ->
            val pid = UUID.randomUUID().toString()
            pending.update { it + Pending(pid, uri) }
            importJobs[pid] = viewModelScope.launch {
                try {
                    val att = MediaUtils.importUri(ctx, uid, uri) { p -> updatePending(pid) { it.copy(progress = p) } }
                    updatePending(pid) { it.copy(att = att, progress = 1f) }
                } catch (e: CancellationException) { throw e
                } catch (e: Exception) { updatePending(pid) { it.copy(error = e.message ?: "Could not import this file.") } }
            }
        }
    }

    private fun updatePending(id: String, f: (Pending) -> Pending) = pending.update { l -> l.map { if (it.id == id) f(it) else it } }

    fun removePending(id: String) {
        importJobs.remove(id)?.cancel()
        pending.value.find { it.id == id }?.att?.let { File(it.path).delete(); it.thumbPath?.let { t -> File(t).delete() } }
        pending.update { l -> l.filter { it.id != id } }
    }

    // ----- backend info -----
    fun refreshStatus() = viewModelScope.launch {
        statusLoading.value = true; statusError.value = null
        try { statuses.value = api.status() } catch (e: BackendException) { statusError.value = e.message } catch (e: CancellationException) { throw e }
        try { usage.value = api.usage() } catch (_: Exception) {}
        statusLoading.value = false
    }

    fun refreshUsage() = viewModelScope.launch { runCatching { usage.value = api.usage() } }

    // ----- sending -----
    fun cancelWork() { workJob?.cancel() }

    fun send(text: String) {
        val p = pending.value
        if (busy.value != null || p.any { it.att == null && it.error == null }) return
        val atts = p.mapNotNull { it.att }
        if (text.isBlank() && atts.isEmpty()) return
        pending.value = emptyList()
        workJob = viewModelScope.launch { process(text.trim(), atts) }
    }

    private suspend fun process(text: String, newAtts: List<Attachment>) {
        var chatId = currentChatId.value
        val history = messages.value.filter { it.status == "done" }.takeLast(10)
        var processingMsg: Message? = null
        try {
            if (chatId == null) {
                chatId = repo.createChat(uid, (text.ifBlank { "Media edit" }).take(40))
                currentChatId.value = chatId
            }
            repo.addMessage(uid, chatId, Message(UUID.randomUUID().toString(), "user", text, newAtts.map { it.copy(role = "input") }, System.currentTimeMillis()))

            // current project = source media + cumulative plan
            var sources: List<Attachment>; var plan: EditPlan
            if (newAtts.isNotEmpty()) {
                val vid = newAtts.firstOrNull { it.isVideo }
                sources = if (vid != null) listOf(vid) else newAtts.filter { !it.isVideo }
                plan = EditPlan()
            } else {
                val c = repo.getChat(uid, chatId)
                sources = c?.sourceJson?.let { runCatching { AppJson.decodeFromString(ListSerializer(Attachment.serializer()), it) }.getOrNull() }.orEmpty()
                plan = c?.planJson?.let { runCatching { AppJson.decodeFromString(EditPlan.serializer(), it) }.getOrNull() } ?: EditPlan()
            }
            sources = sources.filter { File(it.path).exists() }

            val pm = Message(UUID.randomUUID().toString(), "assistant", "Working on it…", emptyList(), System.currentTimeMillis() + 1, "processing")
            processingMsg = pm
            repo.addMessage(uid, chatId, pm)
            busy.value = Busy("Analyzing your request…")

            // 1) ask the AI for a plan
            val frames = if (sendFrames.value && sources.isNotEmpty()) MediaUtils.frames(sources, if (newAtts.isNotEmpty()) 6 else 3) else emptyList()
            val lang = LANGUAGES.firstOrNull { it.first == language.value }?.second ?: "English"
            val msgs = history.map { ChatMsg(it.role, it.text.ifBlank { "(media)" }) } +
                ChatMsg("user", text.ifBlank { "(I attached media, no text)" }, frames)
            val res = api.chat(ChatReq(model.value, systemPrompt(lang, sources, plan, frames.isNotEmpty()), msgs))
            res.usage.let { u -> usage.update { UsageRes(u.dailyLimit, u.used, u.remaining, it?.history.orEmpty()) } }
            val reply = parseAiReply(res.text)
            val modelLabel = "${res.providerLabel} · ${res.model}"

            // 2) execute the plan with a real engine
            val outputs = mutableListOf<Attachment>()
            var footer = ""
            var finalText = reply.reply.ifBlank { "Done." }
            var newPlan = plan
            if (reply.action == "edit" && sources.isNotEmpty()) {
                newPlan = (reply.plan ?: plan).sanitized(sources.first().durationMs / 1000.0)
                val dir = File(MediaUtils.mediaDir(ctx, uid), "out").apply { mkdirs() }
                if (sources.first().isVideo) {
                    val src = sources.first()
                    val out = File(dir, "${UUID.randomUUID()}.mp4")
                    busy.value = Busy("Rendering video…", 0f)
                    try {
                        try { VideoEditor.export(ctx, src, newPlan, out, false) { p -> busy.value = Busy("Rendering video…", p) } }
                        catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            busy.value = Busy("Retrying at lower resolution…", 0f)
                            VideoEditor.export(ctx, src, newPlan, out, true) { p -> busy.value = Busy("Retrying at lower resolution…", p) }
                        }
                        val probe = MediaUtils.probeVideo(out.absolutePath) ?: throw IllegalStateException("The exported file is empty or unreadable.")
                        val thumb = File(dir, "${out.nameWithoutExtension}_t.jpg"); MediaUtils.videoThumb(out.absolutePath, thumb)
                        outputs += Attachment(UUID.randomUUID().toString(), "video", out.absolutePath, thumb.takeIf { it.exists() }?.absolutePath,
                            "MOTION_AI_${System.currentTimeMillis() / 1000}.mp4", out.length(), probe.first, probe.second, probe.third, "output")
                        footer = "\n\nExported ${probe.second}×${probe.third} · ${MediaUtils.fmtDuration(probe.first)} · ${MediaUtils.fmtSize(out.length())}"
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) {
                        out.delete()
                        finalText = "I could not render the video: ${e.message ?: "export failed"}. Nothing was changed; your original is untouched."
                        newPlan = plan
                    }
                } else {
                    busy.value = Busy("Editing photo…")
                    val failures = mutableListOf<String>()
                    for ((i, src) in sources.withIndex()) {
                        try {
                            var bmp = withContext(Dispatchers.IO) { MediaUtils.decodeBitmap(src.path, 2560) } ?: throw IllegalStateException("cannot read image")
                            if (newPlan.hasGenerative) {
                                busy.value = Busy("Generating with AI image model…")
                                try {
                                    val b64 = withContext(Dispatchers.IO) { MediaUtils.imageBase64(src.path, 1024) } ?: throw IllegalStateException("cannot encode image")
                                    val r = api.imageEdit(ImageEditReq(if (model.value == "gemini" || model.value == "cloudflare") model.value else "auto", newPlan.generativePrompt!!, b64))
                                    usage.update { u -> u?.copy(used = r.usage.used, remaining = r.usage.remaining, dailyLimit = r.usage.dailyLimit) }
                                    val bytes = android.util.Base64.decode(r.imageBase64, android.util.Base64.DEFAULT)
                                    bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalStateException("provider returned an invalid image")
                                    footer += "\n\nAI image edit by ${r.providerLabel}."
                                } catch (e: CancellationException) { throw e
                                } catch (e: Exception) {
                                    failures += "AI image generation failed (${e.message}); only local adjustments were applied."
                                }
                            }
                            val result = withContext(Dispatchers.Default) { ImageEditor.apply(bmp, newPlan) }
                            val f = File(dir, "${UUID.randomUUID()}.jpg"); withContext(Dispatchers.IO) { MediaUtils.saveJpeg(result, f, 92) }
                            if (!f.exists() || f.length() == 0L) throw IllegalStateException("could not save the result")
                            val t = File(dir, "${f.nameWithoutExtension}_t.jpg"); withContext(Dispatchers.IO) { MediaUtils.saveJpeg(MediaUtils.scaleTo(result, 512), t, 80) }
                            outputs += Attachment(UUID.randomUUID().toString(), "image", f.absolutePath, t.absolutePath, "MOTION_AI_${System.currentTimeMillis() / 1000}_$i.jpg", f.length(), 0, result.width, result.height, "output")
                        } catch (e: CancellationException) { throw e
                        } catch (e: Exception) { failures += "Image ${i + 1}: ${e.message}" }
                    }
                    if (outputs.isEmpty()) { finalText = "I could not edit the photo: ${failures.joinToString("; ")}"; newPlan = plan }
                    else if (failures.isNotEmpty()) footer += "\n\n" + failures.distinct().joinToString("\n")
                }
            } else if (reply.action == "edit") {
                finalText = "There is no photo or video in this conversation yet. Attach one and tell me what you want."
            }

            if (newAtts.isNotEmpty() || outputs.isNotEmpty()) {
                repo.setProject(uid, chatId, AppJson.encodeToString(ListSerializer(Attachment.serializer()), sources), AppJson.encodeToString(EditPlan.serializer(), newPlan))
            }
            repo.updateMessage(uid, chatId, pm.copy(text = finalText + footer, attachments = outputs, status = "done", model = modelLabel))
            processingMsg = null
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                val id = chatId; val pm = processingMsg
                if (id != null && pm != null) runCatching { repo.updateMessage(uid, id, pm.copy(text = "Cancelled.", status = "failed")) }
            }
            throw e
        } catch (e: Exception) {
            val msg = when (e) {
                is BackendException -> when (e.code) {
                    "quota" -> e.message ?: "Daily credits used up."
                    "provider_rate_limited", "rate_limited" -> "The selected AI provider is rate-limited right now. Try again in a minute or switch to Auto. (${e.message})"
                    else -> e.message ?: "Request failed."
                }
                else -> e.message ?: "Something went wrong."
            }
            val id = chatId; val pm = processingMsg
            if (id != null) runCatching {
                if (pm != null) repo.updateMessage(uid, id, pm.copy(text = msg, status = "failed"))
                else repo.addMessage(uid, id, Message(UUID.randomUUID().toString(), "assistant", msg, emptyList(), System.currentTimeMillis() + 1, "failed"))
            }
        } finally {
            busy.value = null
        }
    }

    fun saveToGallery(a: Attachment) = viewModelScope.launch {
        val ok = withContext(Dispatchers.IO) { MediaUtils.saveToGallery(ctx, a) }
        toast.tryEmit(if (ok) "Saved to gallery (Movies/Pictures › MotionAI)" else "Could not save to gallery")
    }

    // ----- settings actions -----
    fun setModel(v: String) = viewModelScope.launch { prefs.setModel(v) }
    fun setTheme(v: String) = viewModelScope.launch { prefs.setTheme(v) }
    fun setLanguage(v: String) = viewModelScope.launch { prefs.setLanguage(v) }
    fun setSendFrames(v: Boolean) = viewModelScope.launch { prefs.setSendFrames(v) }

    fun deleteAccount(onDone: () -> Unit) = viewModelScope.launch {
        try {
            repo.deleteAll(uid)
            File(ctx.filesDir, "media/$uid").deleteRecursively()
            AuthRepo().deleteUser()
            onDone()
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) { toast.tryEmit(AuthRepo.friendly(e)) }
    }

    private fun systemPrompt(lang: String, sources: List<Attachment>, plan: EditPlan, hasFrames: Boolean): String {
        val media = if (sources.isEmpty()) "No media attached in this conversation yet." else sources.joinToString("; ") {
            if (it.isVideo) "video ${it.width}x${it.height}, ${"%.1f".format(it.durationMs / 1000.0)} s" else "photo ${it.width}x${it.height}"
        }
        return """
You are MOTION AI's editing planner inside a chat app. The app edits real photos and videos ON THE DEVICE by executing a JSON plan. You only plan; you never claim the edit is finished.
${if (hasFrames) "You are given sampled frames of the media (not the full video, no audio). Do not claim to hear audio." else "You cannot see the media in this message."}

Answer with ONE JSON object and nothing else:
{"reply": string, "action": "chat" | "edit", "plan": { ...complete plan... }}
- action "edit" only when the media should be re-rendered. Otherwise "chat" (plan may be omitted).
- Always return the COMPLETE plan = current plan with the requested changes applied (not a diff). Requests like "make it darker" modify the current values.
- reply: 1-3 short sentences in $lang describing what you will do. Never say it is already done.

Plan fields (all optional, defaults shown):
trimStartSec 0, trimEndSec 0 (0 = to the end), aspect "original" | "9:16" | "16:9" | "1:1" | "4:5" (center crop),
speed 1.0 (0.25-4), brightness 0 (-0.6..0.6, negative = darker), contrast 0 (-0.6..0.6), saturation 0 (-1..1), warmth 0 (-1 cool..1 warm),
grayscale false, rotate 0|90|180|270,
zoom {"mode":"none"|"slow_in"|"pulse","amount":0.12 (0-0.5),"bpm":120}  (pulse = zoom punch on every beat at the bpm YOU choose; you cannot detect the real beat of the music),
texts [{"text","startSec","endSec","position":"top"|"center"|"bottom"}] (captions/subtitles/titles; times refer to the FINAL video timeline),
volume 1.0 (0-2), mute false,
generativePrompt string (PHOTOS ONLY: triggers a real AI image model for restyle/background change; use only when the request needs generated pixels).

Cinematic look suggestion: slightly lower brightness, higher contrast, slightly lower saturation, warmth around 0.2, aspect 16:9 or original.

NOT supported by this engine (say so plainly in reply and offer the closest supported alternative): transitions between multiple clips, stabilization, object removal, video background replacement, generating new video footage, music/audio generation, real beat detection, face editing.

Current media: $media
Current plan: ${AppJson.encodeToString(EditPlan.serializer(), plan)}
""".trimIndent()
    }
}
