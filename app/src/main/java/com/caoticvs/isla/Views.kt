package com.caoticvs.isla

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.ViewOutlineProvider
import kotlin.math.abs
import kotlin.math.sin

/** Barras de ecualizador animadas para la música. */
class WaveView(context: Context) : View(context) {
    var playing = true
        set(v) { field = v; invalidate() }
    var color: Int = Color.WHITE
        set(v) { field = v; paint.color = v; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val rect = RectF()
    private val start = System.nanoTime()
    private val phases = floatArrayOf(0f, 1.7f, 0.6f, 2.4f, 1.1f)
    private val speeds = floatArrayOf(7.0f, 9.5f, 6.2f, 8.4f, 10.3f)

    override fun onDraw(canvas: Canvas) {
        val n = 5
        val w = width.toFloat()
        val h = height.toFloat()
        val gap = w / (n * 2.2f)
        val bw = (w - gap * (n - 1)) / n
        val t = (System.nanoTime() - start) / 1_000_000_000f
        for (i in 0 until n) {
            val amp = if (playing) 0.25f + 0.75f * abs(sin(t * speeds[i] / 3f + phases[i])) else 0.18f
            val bh = (h * amp).coerceAtLeast(bw)
            val x = i * (bw + gap)
            rect.set(x, (h - bh) / 2f, x + bw, (h + bh) / 2f)
            canvas.drawRoundRect(rect, bw / 2f, bw / 2f, paint)
        }
        if (playing && isAttachedToWindow) postInvalidateOnAnimation()
    }
}

/** Recorta cualquier vista con esquinas redondeadas. */
fun View.roundCorners(radiusPx: Float) {
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }
    clipToOutline = true
}

/** Color promedio, aclarado, para teñir controles con la portada. */
fun Bitmap.vividColor(): Int {
    return try {
        val px = Bitmap.createScaledBitmap(this, 1, 1, true).getPixel(0, 0)
        val hsv = FloatArray(3)
        Color.colorToHSV(px, hsv)
        hsv[1] = (hsv[1] * 1.3f).coerceIn(0.35f, 1f)
        hsv[2] = hsv[2].coerceIn(0.85f, 1f)
        Color.HSVToColor(hsv)
    } catch (_: Exception) { Color.WHITE }
}
