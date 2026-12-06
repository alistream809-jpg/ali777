package com.motionai.app.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

object MediaUtils {
    const val MAX_VIDEO_BYTES = 1_500_000_000L

    fun mediaDir(ctx: Context, uid: String) = File(ctx.filesDir, "media/$uid").apply { mkdirs() }

    fun fmtDuration(ms: Long): String {
        val s = ms / 1000; return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    fun fmtSize(b: Long): String = when {
        b >= 1_000_000_000 -> String.format(Locale.US, "%.2f GB", b / 1e9)
        b >= 1_000_000 -> String.format(Locale.US, "%.1f MB", b / 1e6)
        else -> String.format(Locale.US, "%d KB", (b / 1000).coerceAtLeast(1))
    }

    /** Copies the picked file into app storage (with progress + cancellation) and reads real metadata. */
    suspend fun importUri(ctx: Context, uid: String, uri: Uri, onProgress: (Float) -> Unit): Attachment =
        withContext(Dispatchers.IO) {
            val cr = ctx.contentResolver
            val mime = cr.getType(uri) ?: throw MediaException("Unknown file type.")
            val isVideo = mime.startsWith("video/")
            if (!isVideo && !mime.startsWith("image/")) throw MediaException("Unsupported file type: $mime")
            var name = "media"; var size = -1L
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0) ?: name
                    size = if (c.isNull(1)) -1L else c.getLong(1)
                }
            }
            if (isVideo && size > MAX_VIDEO_BYTES) throw MediaException("This video is larger than 1.5 GB. Please trim it first.")
            val dir = mediaDir(ctx, uid)
            if (size > 0 && dir.usableSpace < size * 2) throw MediaException("Not enough free storage for this file.")
            val id = UUID.randomUUID().toString()
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: if (isVideo) "mp4" else "jpg"
            val dest = File(dir, "$id.$ext")
            try {
                val input = cr.openInputStream(uri) ?: throw MediaException("Cannot open this file.")
                input.use { inp ->
                    dest.outputStream().use { out ->
                        val buf = ByteArray(256 * 1024); var copied = 0L
                        while (true) {
                            val n = inp.read(buf); if (n < 0) break
                            out.write(buf, 0, n); copied += n
                            ensureActive()
                            if (size > 0) onProgress((copied.toFloat() / size).coerceIn(0f, 1f))
                        }
                    }
                }
                val thumb = File(dir, "${id}_t.jpg")
                if (isVideo) {
                    val r = MediaMetadataRetriever()
                    try {
                        r.setDataSource(dest.absolutePath)
                        val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                        var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                        if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
                        val frame = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                            ?: r.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        if (dur <= 0 || w <= 0 || h <= 0 || frame == null) throw MediaException("This video cannot be read (unsupported or corrupted).")
                        saveJpeg(scaleTo(frame, 512), thumb, 80)
                        Attachment(id, "video", dest.absolutePath, thumb.absolutePath, name, dest.length(), dur, w, h)
                    } catch (e: RuntimeException) {
                        throw MediaException("This video cannot be read (unsupported or corrupted).")
                    } finally { r.release() }
                } else {
                    val bmp = decodeBitmap(dest.absolutePath, 4096) ?: throw MediaException("This image cannot be read.")
                    saveJpeg(scaleTo(bmp, 512), thumb, 80)
                    Attachment(id, "image", dest.absolutePath, thumb.absolutePath, name, dest.length(), 0, bmp.width, bmp.height)
                }
            } catch (t: Throwable) {
                dest.delete(); throw t
            }
        }

    /** Decodes with EXIF rotation applied and a max side length. */
    fun decodeBitmap(path: String, maxDim: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0) return null
        var sample = 1
        while (max(o.outWidth, o.outHeight) / sample > maxDim * 2) sample *= 2
        val bmp = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val deg = try {
            when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: Exception) { 0f }
        val rotated = if (deg != 0f) Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg) }, true) else bmp
        return scaleTo(rotated, maxDim)
    }

    fun scaleTo(b: Bitmap, maxDim: Int): Bitmap {
        val m = max(b.width, b.height)
        if (m <= maxDim) return b
        val f = maxDim.toFloat() / m
        return Bitmap.createScaledBitmap(b, (b.width * f).roundToInt().coerceAtLeast(1), (b.height * f).roundToInt().coerceAtLeast(1), true)
    }

    fun saveJpeg(b: Bitmap, f: File, q: Int = 90) { f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, q, it) } }

    private fun b64(b: Bitmap): String {
        val bos = ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.JPEG, 80, bos)
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    /** Base64 JPEG frames used for AI "video understanding" (providers see sampled frames, not the video file). */
    suspend fun frames(sources: List<Attachment>, count: Int): List<String> = withContext(Dispatchers.IO) {
        val out = mutableListOf<String>()
        val first = sources.firstOrNull() ?: return@withContext out
        if (first.isVideo) {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(first.path)
                for (i in 0 until count) {
                    val t = (first.durationMs * 1000L * (i + 0.5) / count).toLong()
                    r.getFrameAtTime(t, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { out += b64(scaleTo(it, 768)) }
                }
            } finally { r.release() }
        } else {
            sources.take(minOf(count, 4)).forEach { a -> decodeBitmap(a.path, 1024)?.let { out += b64(it) } }
        }
        out
    }

    fun imageBase64(path: String, maxDim: Int = 1024): String? = decodeBitmap(path, maxDim)?.let { b64(it) }

    /** Reads real properties of an exported file so we only report what actually exists. */
    fun probeVideo(path: String): Triple<Long, Int, Int>? {
        val f = File(path); if (!f.exists() || f.length() == 0L) return null
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            if (dur > 0 && w > 0 && h > 0) Triple(dur, w, h) else null
        } catch (e: Exception) { null } finally { r.release() }
    }

    fun videoThumb(path: String, out: File): Boolean {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(path)
            val f = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return false
            saveJpeg(scaleTo(f, 512), out, 80); true
        } catch (e: Exception) { false } finally { r.release() }
    }

    fun saveToGallery(ctx: Context, a: Attachment): Boolean {
        val src = File(a.path); if (!src.exists()) return false
        val mime = if (a.isVideo) "video/mp4" else if (a.path.endsWith(".png")) "image/png" else "image/jpeg"
        val collection = if (a.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "MOTIONAI_${System.currentTimeMillis()}.${src.extension}")
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (a.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/MotionAI")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = ctx.contentResolver.insert(collection, values) ?: return false
        return try {
            ctx.contentResolver.openOutputStream(uri)?.use { o -> src.inputStream().use { it.copyTo(o) } } ?: return false
            ctx.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            true
        } catch (e: Exception) { ctx.contentResolver.delete(uri, null, null); false }
    }
}
