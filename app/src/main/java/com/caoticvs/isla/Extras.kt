package com.caoticvs.isla

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Barras rojas que se mueven como una grabación de voz (no podemos oír el micrófono de otra app). */
class RecBarsView(context: Context) : View(context) {
    var color = 0xFFFF453A.toInt()
    var barW = 3f * context.resources.displayMetrics.density
    var gap = 2.5f * context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val levels = ArrayDeque<Float>()
    private var last = 0L
    private val rnd = java.util.Random()

    override fun onDraw(c: Canvas) {
        val now = System.currentTimeMillis()
        val n = max(1, ((width + gap) / (barW + gap)).toInt())
        if (now - last > 90 || levels.size < n) {
            last = now
            // Voz: picos con algo de continuidad
            val prev = levels.lastOrNull() ?: 0.3f
            val v = (prev * 0.45f + (0.12f + rnd.nextFloat() * rnd.nextFloat() * 1.1f) * 0.55f).coerceIn(0.1f, 1f)
            levels.addLast(v)
            while (levels.size < n) levels.addFirst(0.12f)
            while (levels.size > n) levels.removeFirst()
        }
        paint.color = color
        paint.strokeWidth = barW
        val cy = height / 2f
        var x = width - barW / 2f
        for (i in levels.indices.reversed()) {
            val hh = max(barW, levels[i] * height * 0.9f) / 2f
            c.drawLine(x, cy - hh + barW / 2, x, cy + hh - barW / 2, paint)
            x -= barW + gap
            if (x < 0) break
        }
        postInvalidateDelayed(FRAME_30)
    }
}

/** Fondo verde con olas en movimiento para la tarjeta de carga. */
class ChargeWavesView(context: Context) : View(context) {
    var level = 50
    var topColor = 0xFF7BD86B.toInt()
    var bottomColor = 0xFF2E9E3E.toInt()
    var radius = 24f * context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wave2 = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val clip = Path()
    private val t0 = System.currentTimeMillis()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        clip.reset(); clip.addRoundRect(RectF(0f, 0f, w, h), radius, radius, Path.Direction.CW)
        c.save(); c.clipPath(clip)
        paint.shader = LinearGradient(0f, 0f, 0f, h, topColor, bottomColor, Shader.TileMode.CLAMP)
        val t = (System.currentTimeMillis() - t0) / 1000f
        // La altura de las olas sigue el nivel de la batería
        val base = h * (0.62f - level / 100f * 0.5f)
        fun wave(p: Paint, amp: Float, len: Float, speed: Float, off: Float) {
            path.reset(); path.moveTo(0f, h)
            var x = 0f
            while (x <= w + 4f) {
                path.lineTo(x, base + off + amp * sin((x / len + t * speed) * 2 * Math.PI).toFloat())
                x += 6f
            }
            path.lineTo(w, h); path.close()
            c.drawPath(path, p)
        }
        wave2.shader = paint.shader; wave2.alpha = 110
        wave(wave2, h * 0.06f, w * 0.55f, 0.35f, -h * 0.04f)
        wave(paint, h * 0.05f, w * 0.8f, -0.25f, 0f)
        c.restore()
        postInvalidateDelayed(FRAME_30)
    }
}

/** Control deslizable grueso (intensidad de la linterna). */
class LevelSlider(context: Context) : View(context) {
    var fraction = 1f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var color = 0xFFFFFFFF.toInt()
    var track = 0x33FFFFFF
    var onChange: ((Float, Boolean) -> Unit)? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val h = height.toFloat(); val w = width.toFloat()
        val rad = h / 2f
        paint.color = track
        r.set(0f, 0f, w, h); c.drawRoundRect(r, rad, rad, paint)
        paint.color = color
        r.set(0f, 0f, max(h, w * fraction), h); c.drawRoundRect(r, rad, rad, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { parent?.requestDisallowInterceptTouchEvent(true); set(e.x, false) }
            MotionEvent.ACTION_MOVE -> set(e.x, false)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> set(e.x, true)
        }
        return true
    }

    private fun set(x: Float, done: Boolean) {
        fraction = min(1f, max(0f, x / width))
        onChange?.invoke(fraction, done)
    }
}

/** Ícono de linterna dibujado (cabeza ancha arriba, mango abajo). */
class TorchGlyph(context: Context) : View(context) {
    var color = 0xFFFFFFFF.toInt()
        set(v) { field = v; invalidate() }
    var lit = true
        set(v) { field = v; invalidate() }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val ox = (width - s) / 2f; val oy = (height - s) / 2f
        fun X(f: Float) = ox + f * s
        fun Y(f: Float) = oy + f * s
        paint.color = color
        paint.style = Paint.Style.FILL
        // Cabeza
        path.reset()
        path.moveTo(X(0.28f), Y(0.12f)); path.lineTo(X(0.72f), Y(0.12f))
        path.lineTo(X(0.72f), Y(0.24f)); path.lineTo(X(0.62f), Y(0.40f))
        path.lineTo(X(0.38f), Y(0.40f)); path.lineTo(X(0.28f), Y(0.24f)); path.close()
        c.drawPath(path, paint)
        // Mango
        val r = 0.05f * s
        c.drawRoundRect(RectF(X(0.38f), Y(0.43f), X(0.62f), Y(0.90f)), r, r, paint)
        // Botón
        paint.color = if (lit) 0xFF000000.toInt() else color
        c.drawCircle(X(0.5f), Y(0.56f), 0.045f * s, paint)
    }
}

/** Botón de encendido dibujado (círculo abierto con una raya), sobre un círculo de color. */
class PowerButton(context: Context) : View(context) {
    var bg = 0xFFFF453A.toInt()
    var fg = 0xFFFFFFFF.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        paint.style = Paint.Style.FILL; paint.color = bg
        c.drawCircle(cx, cy, s / 2f, paint)
        paint.style = Paint.Style.STROKE; paint.color = fg
        paint.strokeWidth = s * 0.075f; paint.strokeCap = Paint.Cap.ROUND
        val r = s * 0.22f
        c.drawArc(RectF(cx - r, cy - r + s * 0.03f, cx + r, cy + r + s * 0.03f), -60f, 300f, false, paint)
        c.drawLine(cx, cy - s * 0.25f, cx, cy - s * 0.02f, paint)
    }
}
