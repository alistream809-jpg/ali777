package com.motionai.app.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val AppJson = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true; isLenient = true }

@Serializable
data class Attachment(
    val id: String,
    val kind: String, // "image" | "video"
    val path: String,
    val thumbPath: String? = null,
    val name: String = "",
    val sizeBytes: Long = 0,
    val durationMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val role: String = "input", // "input" | "output"
) {
    val isVideo: Boolean get() = kind == "video"
}

data class Message(
    val id: String,
    val role: String, // "user" | "assistant"
    val text: String,
    val attachments: List<Attachment> = emptyList(),
    val createdAt: Long,
    val status: String = "done", // done | processing | failed
    val model: String? = null,
)

data class Chat(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val sourceJson: String? = null,
    val planJson: String? = null,
)

// ----- Editing plan produced by the AI and executed by the on-device engine -----

@Serializable
data class TextItem(
    val text: String = "",
    val startSec: Double = 0.0,
    val endSec: Double = 3.0,
    val position: String = "bottom", // top | center | bottom
)

@Serializable
data class Zoom(val mode: String = "none", val amount: Double = 0.12, val bpm: Double = 120.0) // none | slow_in | pulse

@Serializable
data class EditPlan(
    val trimStartSec: Double = 0.0,
    val trimEndSec: Double = 0.0, // 0 = until the end
    val aspect: String = "original", // original | 9:16 | 16:9 | 1:1 | 4:5
    val speed: Double = 1.0,
    val brightness: Double = 0.0,
    val contrast: Double = 0.0,
    val saturation: Double = 0.0,
    val warmth: Double = 0.0,
    val grayscale: Boolean = false,
    val rotate: Int = 0,
    val zoom: Zoom = Zoom(),
    val texts: List<TextItem> = emptyList(),
    val volume: Double = 1.0,
    val mute: Boolean = false,
    val generativePrompt: String? = null, // photos only: sent to a real image-generation provider
) {
    fun sanitized(durationSec: Double): EditPlan {
        val dur = if (durationSec > 0) durationSec else Double.MAX_VALUE
        val s = trimStartSec.coerceIn(0.0, (dur - 0.5).coerceAtLeast(0.0))
        val e = if (trimEndSec <= 0.0) 0.0 else trimEndSec.coerceIn(s + 0.5, dur)
        return copy(
            trimStartSec = s, trimEndSec = if (durationSec > 0 && e >= durationSec - 0.05) 0.0 else e,
            aspect = if (aspect in setOf("original", "9:16", "16:9", "1:1", "4:5")) aspect else "original",
            speed = speed.coerceIn(0.25, 4.0),
            brightness = brightness.coerceIn(-0.6, 0.6), contrast = contrast.coerceIn(-0.6, 0.6),
            saturation = saturation.coerceIn(-1.0, 1.0), warmth = warmth.coerceIn(-1.0, 1.0),
            rotate = if (rotate in setOf(0, 90, 180, 270)) rotate else 0,
            zoom = zoom.copy(
                mode = if (zoom.mode in setOf("none", "slow_in", "pulse")) zoom.mode else "none",
                amount = zoom.amount.coerceIn(0.0, 0.5), bpm = zoom.bpm.coerceIn(60.0, 200.0),
            ),
            texts = texts.filter { it.text.isNotBlank() }.take(8).map {
                it.copy(position = if (it.position in setOf("top", "center", "bottom")) it.position else "bottom",
                    startSec = it.startSec.coerceAtLeast(0.0), endSec = it.endSec.coerceAtLeast(it.startSec + 0.5))
            },
            volume = volume.coerceIn(0.0, 2.0),
        )
    }

    val hasGenerative get() = !generativePrompt.isNullOrBlank()
}

@Serializable
data class AiReply(val reply: String = "", val action: String = "chat", val plan: EditPlan? = null)

fun parseAiReply(raw: String): AiReply {
    val s = raw.indexOf('{'); val e = raw.lastIndexOf('}')
    if (s < 0 || e <= s) return AiReply(reply = raw.trim())
    return try {
        AppJson.decodeFromString(AiReply.serializer(), raw.substring(s, e + 1))
    } catch (t: Exception) {
        AiReply(reply = "I could not produce a valid editing plan from that. Please rephrase the request.")
    }
}

// ----- Backend DTOs -----

@Serializable data class ChatMsg(val role: String, val content: String, val images: List<String> = emptyList())
@Serializable data class ChatReq(val provider: String, val system: String, val messages: List<ChatMsg>)
@Serializable data class UsageInfo(val dailyLimit: Int = 0, val used: Int = 0, val remaining: Int = 0, val cost: Int = 0)
@Serializable
data class ChatRes(
    val text: String = "", val provider: String = "", val providerLabel: String = "", val model: String = "",
    val providerLimits: String? = null, val tried: List<String> = emptyList(), val usage: UsageInfo = UsageInfo(),
)
@Serializable
data class ProviderStatus(
    val id: String, val label: String = "", val model: String = "", val configured: Boolean = false,
    val state: String = "unknown", val latencyMs: Long = 0, val detail: String? = null, val vision: Boolean = false,
    val imageEdit: Boolean = false, val video: String = "", val free: String = "", val remaining: String? = null,
)
@Serializable data class StatusRes(val providers: List<ProviderStatus> = emptyList())
@Serializable data class UsageDay(val day: String, val used: Int)
@Serializable data class UsageRes(val dailyLimit: Int = 0, val used: Int = 0, val remaining: Int = 0, val history: List<UsageDay> = emptyList())
@Serializable data class ImageEditReq(val provider: String, val prompt: String, val imageBase64: String)
@Serializable
data class ImageEditRes(
    val imageBase64: String = "", val mime: String = "image/png", val provider: String = "", val providerLabel: String = "",
    val text: String = "", val usage: UsageInfo = UsageInfo(),
)

class BackendException(val code: String, message: String, val status: Int = 0) : Exception(message)
class MediaException(message: String) : Exception(message)
