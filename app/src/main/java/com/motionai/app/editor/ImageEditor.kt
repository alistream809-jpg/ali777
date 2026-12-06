package com.motionai.app.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.motionai.app.data.EditPlan
import kotlin.math.max
import kotlin.math.roundToInt

/** Real on-device photo adjustments. Generative edits come from the backend (see ChatViewModel). */
object ImageEditor {
    private fun ratio(aspect: String): Float? = when (aspect) {
        "9:16" -> 9f / 16f; "16:9" -> 16f / 9f; "1:1" -> 1f; "4:5" -> 4f / 5f; else -> null
    }

    fun apply(src: Bitmap, plan: EditPlan): Bitmap {
        var bmp = src
        if (plan.rotate != 0) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(plan.rotate.toFloat()) }, true)

        // Crop: aspect ratio and zoom (both are centered crops)
        val zoom = if (plan.zoom.mode != "none") 1f + plan.zoom.amount.toFloat() else 1f
        var cw = bmp.width.toFloat(); var ch = bmp.height.toFloat()
        ratio(plan.aspect)?.let { r -> if (cw / ch > r) cw = ch * r else ch = cw / r }
        cw /= zoom; ch /= zoom
        val x = ((bmp.width - cw) / 2f).roundToInt().coerceAtLeast(0)
        val y = ((bmp.height - ch) / 2f).roundToInt().coerceAtLeast(0)
        val w = cw.roundToInt().coerceIn(1, bmp.width - x); val h = ch.roundToInt().coerceIn(1, bmp.height - y)
        if (w != bmp.width || h != bmp.height) bmp = Bitmap.createBitmap(bmp, x, y, w, h)

        val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        paint.colorFilter = ColorMatrixColorFilter(colorMatrix(plan))
        canvas.drawBitmap(bmp, 0f, 0f, paint)

        plan.texts.forEach { drawText(canvas, it.text, it.position, out.width, out.height) }
        return out
    }

    private fun colorMatrix(p: EditPlan): ColorMatrix {
        val cm = ColorMatrix()
        cm.setSaturation(if (p.grayscale) 0f else (1f + p.saturation.toFloat()).coerceAtLeast(0f))
        val c = 1f + p.contrast.toFloat()
        val off = p.brightness.toFloat() * 127.5f + (1f - c) * 127.5f
        cm.postConcat(ColorMatrix(floatArrayOf(c, 0f, 0f, 0f, off, 0f, c, 0f, 0f, off, 0f, 0f, c, 0f, off, 0f, 0f, 0f, 1f, 0f)))
        val w = p.warmth.toFloat() * 0.15f
        cm.postConcat(ColorMatrix(floatArrayOf(1f + w, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f - w, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
        return cm
    }

    private fun drawText(canvas: Canvas, text: String, pos: String, w: Int, h: Int) {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD; textSize = max(w, h) * 0.04f
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
        }
        val width = (w * 0.86f).roundToInt()
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, width).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
        val top = when (pos) { "top" -> h * 0.06f; "center" -> (h - layout.height) / 2f; else -> h * 0.94f - layout.height }
        canvas.save(); canvas.translate((w - width) / 2f, top); layout.draw(canvas); canvas.restore()
    }
}
