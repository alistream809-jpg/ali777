@file:Suppress("UnsafeOptInUsageError")

package com.motionai.app.editor

import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.OverlaySettings
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextOverlay
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.motionai.app.data.Attachment
import com.motionai.app.data.EditPlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/** Executes an [EditPlan] with Media3 Transformer and writes a real MP4. */
object VideoEditor {

    private class TimedText(
        text: String, private val startUs: Long, private val endUs: Long, private val yAnchor: Float, sizePx: Int,
    ) : TextOverlay() {
        private val shown = SpannableString(text).apply {
            setSpan(ForegroundColorSpan(Color.WHITE), 0, length, 0)
            setSpan(AbsoluteSizeSpan(sizePx), 0, length, 0)
            setSpan(StyleSpan(Typeface.BOLD), 0, length, 0)
            setSpan(BackgroundColorSpan(0x99000000.toInt()), 0, length, 0)
        }
        private val hidden = SpannableString(" ")
        override fun getText(presentationTimeUs: Long): SpannableString = if (presentationTimeUs in startUs..endUs) shown else hidden
        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
            OverlaySettings.Builder().setBackgroundFrameAnchor(0f, yAnchor).build()
    }

    private fun ratioOf(aspect: String): Float? = when (aspect) {
        "9:16" -> 9f / 16f; "16:9" -> 16f / 9f; "1:1" -> 1f; "4:5" -> 4f / 5f; else -> null
    }

    private fun even(v: Float): Int = ((v / 2f).roundToInt() * 2).coerceAtLeast(2)

    suspend fun export(
        ctx: Context, src: Attachment, plan: EditPlan, out: File, lowMemory: Boolean, onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.Main) {
        val app = ctx.applicationContext
        out.delete()
        val total = src.durationMs
        val startMs = (plan.trimStartSec * 1000).toLong().coerceIn(0, total)
        val endMs = if (plan.trimEndSec > 0) (plan.trimEndSec * 1000).toLong().coerceIn(startMs + 500, total) else total
        val clippedUs = (endMs - startMs) * 1000L

        val item = MediaItem.Builder().setUri(Uri.fromFile(File(src.path)))
            .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(startMs).setEndPositionMs(endMs).build())
            .build()

        val video = mutableListOf<Effect>()
        if (plan.rotate != 0) video += ScaleAndRotateTransformation.Builder().setRotationDegrees(plan.rotate.toFloat()).build()
        if (plan.grayscale) video += RgbFilter.createGrayscaleFilter()
        if (plan.brightness != 0.0) video += Brightness(plan.brightness.toFloat())
        if (plan.contrast != 0.0) video += Contrast(plan.contrast.toFloat())
        if (plan.saturation != 0.0) video += HslAdjustment.Builder().adjustSaturation((plan.saturation * 100).toFloat()).build()
        if (plan.warmth != 0.0) {
            val w = plan.warmth.toFloat() * 0.15f
            video += RgbAdjustment.Builder().setRedScale(1f + w).setBlueScale(1f - w).build()
        }
        val z = plan.zoom
        if (z.mode != "none" && z.amount > 0.0) {
            val amt = z.amount.toFloat()
            val beatUs = (60_000_000.0 / z.bpm).toLong().coerceAtLeast(1)
            video += MatrixTransformation { t: Long ->
                val s = when (z.mode) {
                    "slow_in" -> 1f + amt * (t.toFloat() / clippedUs.coerceAtLeast(1)).coerceIn(0f, 1f)
                    "pulse" -> 1f + amt * (1f - (t % beatUs).toFloat() / beatUs).pow(3)
                    else -> 1f
                }
                Matrix().apply { postScale(s, s) }
            }
        }

        // Output size: aspect ratio crop, optionally capped to 720p on retry (low memory devices).
        val sw = if (plan.rotate == 90 || plan.rotate == 270) src.height else src.width
        val sh = if (plan.rotate == 90 || plan.rotate == 270) src.width else src.height
        val targetRatio = ratioOf(plan.aspect)
        if (lowMemory) {
            val r = targetRatio ?: (sw.toFloat() / sh)
            val (w, h) = if (r < 1f) even(720f) to even(720f / r) else even(720f * r) to even(720f)
            video += Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        } else if (targetRatio != null) {
            video += Presentation.createForAspectRatio(targetRatio, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        }
        if (plan.speed != 1.0) video += SpeedChangeEffect(plan.speed.toFloat())

        if (plan.texts.isNotEmpty()) {
            val base = if (lowMemory) 720 else minOf(sw, sh).let { if (targetRatio != null) minOf(it, max(sw, sh)) else it }
            val size = (base * 0.06f).roundToInt().coerceAtLeast(24)
            val overlays = plan.texts.map {
                val y = when (it.position) { "top" -> 0.75f; "center" -> 0f; else -> -0.75f }
                TimedText(it.text, (it.startSec * 1_000_000).toLong(), (it.endSec * 1_000_000).toLong(), y, size) as TextureOverlay
            }
            video += OverlayEffect(ImmutableList.copyOf(overlays))
        }

        val audio = mutableListOf<AudioProcessor>()
        if (plan.speed != 1.0) audio += SonicAudioProcessor().apply { setSpeed(plan.speed.toFloat()) }
        if (!plan.mute && plan.volume != 1.0) {
            val mixer = ChannelMixingAudioProcessor()
            for (ch in 1..2) mixer.putChannelMixingMatrix(ChannelMixingMatrix.create(ch, ch).scaleBy(plan.volume.toFloat()))
            audio += mixer
        }

        val edited = EditedMediaItem.Builder(item).setEffects(Effects(audio, video)).setRemoveAudio(plan.mute).build()

        suspendCancellableCoroutine<Unit> { cont ->
            val handler = Handler(Looper.getMainLooper())
            val transformer = Transformer.Builder(app)
                .setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { if (cont.isActive) cont.resume(Unit) }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                }).build()
            transformer.start(edited, out.absolutePath)
            val holder = ProgressHolder()
            val poll = object : Runnable {
                override fun run() {
                    if (!cont.isActive) return
                    if (transformer.getProgress(holder) != Transformer.PROGRESS_STATE_NOT_STARTED) onProgress(holder.progress / 100f)
                    handler.postDelayed(this, 300)
                }
            }
            handler.post(poll)
            cont.invokeOnCancellation { handler.post { handler.removeCallbacks(poll); transformer.cancel(); out.delete() } }
        }
    }
}
