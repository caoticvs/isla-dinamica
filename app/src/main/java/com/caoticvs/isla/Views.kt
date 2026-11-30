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

/** Barra de progreso ondulada como el reproductor de los Pixel. Se puede arrastrar para adelantar. */
class SquigglyProgress(context: Context) : View(context) {
    var progress = 0f          // 0..1
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var playing = true
        set(v) { field = v; invalidate() }
    var color: Int = Color.WHITE
        set(v) { field = v; wave.color = v; thumb.color = v; rest.color = v; rest.alpha = 70; invalidate() }
    var onSeek: ((Float) -> Unit)? = null
    var onDrag: ((Boolean) -> Unit)? = null

    private val d = context.resources.displayMetrics.density
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f * d; strokeCap = Paint.Cap.ROUND
    }
    private val rest = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4f * d; strokeCap = Paint.Cap.ROUND; alpha = 70
    }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = android.graphics.Path()
    private var amp = 1f
    private var dragging = false
    private val start = System.nanoTime()

    override fun onDraw(canvas: Canvas) {
        val pad = 8f * d
        val w = width - pad * 2
        val cy = height / 2f
        val x = pad + w * progress
        val target = if (playing && !dragging) 1f else 0f
        amp += (target - amp) * 0.12f
        val t = (System.nanoTime() - start) / 1_000_000_000f
        val wl = 20f * d
        val a = 3.2f * d * amp
        path.reset()
        path.moveTo(pad, cy)
        var px = pad
        while (px <= x) {
            path.lineTo(px, cy + a * sin(((px - pad) / wl - t * 0.9f) * 2f * Math.PI.toFloat()))
            px += 2f
        }
        canvas.drawPath(path, wave)
        if (x + 6f * d < width - pad) canvas.drawLine(x + 6f * d, cy, width - pad, cy, rest)
        val r = 5f * d
        rect.set(x - 2f * d, cy - r * 2.2f, x + 2f * d, cy + r * 2.2f)
        canvas.drawRoundRect(rect, 2f * d, 2f * d, thumb)
        if (isAttachedToWindow && (playing || abs(amp - target) > 0.01f)) postInvalidateOnAnimation()
    }
    private val rect = RectF()

    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        val pad = 8f * d
        val p = ((e.x - pad) / (width - pad * 2)).coerceIn(0f, 1f)
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                dragging = true; onDrag?.invoke(true); parent?.requestDisallowInterceptTouchEvent(true); progress = p
            }
            android.view.MotionEvent.ACTION_MOVE -> progress = p
            android.view.MotionEvent.ACTION_UP -> {
                progress = p; dragging = false; onDrag?.invoke(false); onSeek?.invoke(p); invalidate()
            }
            android.view.MotionEvent.ACTION_CANCEL -> { dragging = false; onDrag?.invoke(false) }
        }
        return true
    }
}

/** Ícono de batería que se llena, con rayo cuando está cargando. */
class BatteryGlyph(context: Context) : View(context) {
    var level = 50
        set(v) { field = v.coerceIn(0, 100); invalidate() }
    var charging = true
    var color: Int = Color.GREEN
        set(v) { field = v; fill.color = v; stroke.color = v; invalidate() }
    private val d = context.resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * d }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bolt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val r = RectF()
    private val p = android.graphics.Path()
    private var shown = 0f

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val bh = h * 0.56f; val bw = w * 0.82f
        val top = (h - bh) / 2f
        r.set(stroke.strokeWidth, top, bw, top + bh)
        stroke.alpha = 150
        canvas.drawRoundRect(r, 3.5f * d, 3.5f * d, stroke)
        r.set(bw + 1.5f * d, top + bh * 0.3f, bw + 3.5f * d, top + bh * 0.7f)
        canvas.drawRoundRect(r, d, d, fill)
        shown += (level - shown) * 0.12f
        val inner = 2.6f * d
        val fw = (bw - stroke.strokeWidth - inner * 2) * shown / 100f
        r.set(stroke.strokeWidth + inner, top + inner, stroke.strokeWidth + inner + fw, top + bh - inner)
        canvas.drawRoundRect(r, 2f * d, 2f * d, fill)
        if (charging) {
            val cx = (stroke.strokeWidth + bw) / 2f; val cy = h / 2f; val s = bh * 0.42f
            p.reset()
            p.moveTo(cx + s * 0.15f, cy - s); p.lineTo(cx - s * 0.45f, cy + s * 0.1f); p.lineTo(cx - s * 0.02f, cy + s * 0.1f)
            p.lineTo(cx - s * 0.15f, cy + s); p.lineTo(cx + s * 0.45f, cy - s * 0.1f); p.lineTo(cx + s * 0.02f, cy - s * 0.1f); p.close()
            bolt.color = if (shown > 45) Color.BLACK else fill.color
            canvas.drawPath(p, bolt)
        }
        if (abs(level - shown) > 0.5f) postInvalidateOnAnimation()
    }
}
