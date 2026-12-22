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

/** Barra ondulada con degradado (cian → azul → violeta) y botón blanco, como la de la referencia. */
class WavySlider(context: Context) : View(context) {
    var fraction = 1f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var colors = intArrayOf(0xFF8FE9E6.toInt(), 0xFF6FA8FF.toInt(), 0xFFB58CFF.toInt())
    var track = 0x40FFFFFF
    var onChange: ((Float, Boolean) -> Unit)? = null
    private val d = context.resources.displayMetrics.density
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val path = Path()
    private val t0 = System.currentTimeMillis()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val tr = 7f * d
        val x0 = tr; val x1 = w - tr
        val cy = h / 2f
        val xe = x0 + (x1 - x0) * fraction
        // Resto sin llenar: línea fina
        line.color = track; line.strokeWidth = 3f * d
        if (xe < x1) c.drawLine(xe, cy, x1, cy, line)
        // Parte llena: onda que se mueve
        wave.strokeWidth = 3.5f * d
        wave.shader = LinearGradient(x0, 0f, x1, 0f, colors, null, Shader.TileMode.CLAMP)
        val amp = 3.2f * d; val len = 22f * d
        val ph = ((System.currentTimeMillis() - t0) / 1000f) * 0.8f
        path.reset(); path.moveTo(x0, cy)
        var x = x0
        while (x <= xe) {
            path.lineTo(x, cy + amp * sin(((x - x0) / len - ph) * 2 * Math.PI).toFloat())
            x += 2f
        }
        if (xe > x0) c.drawPath(path, wave)
        c.drawCircle(xe, cy, tr, thumb)
        postInvalidateDelayed(FRAME_30)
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
        val tr = 7f * d
        fraction = (x - tr) / max(1f, width - 2 * tr)
        onChange?.invoke(fraction, done)
    }
}

/** Botón redondo con un símbolo dibujado (pausa, reproducir, vuelta, cerrar). */
class ActionCircle(context: Context, val kind: Kind) : View(context) {
    enum class Kind { PAUSE, PLAY, FLAG, CLOSE, RESET }
    var bg = 0xFF2C2C2E.toInt()
    var fg = 0xFFFFFFFF.toInt()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        p.style = Paint.Style.FILL; p.color = bg
        c.drawCircle(cx, cy, s / 2f, p)
        p.color = fg
        val u = s / 100f
        when (kind) {
            Kind.PAUSE -> {
                val r = 2.5f * u
                c.drawRoundRect(RectF(cx - 13 * u, cy - 15 * u, cx - 4 * u, cy + 15 * u), r, r, p)
                c.drawRoundRect(RectF(cx + 4 * u, cy - 15 * u, cx + 13 * u, cy + 15 * u), r, r, p)
            }
            Kind.PLAY -> {
                path.reset(); path.moveTo(cx - 10 * u, cy - 16 * u); path.lineTo(cx + 16 * u, cy); path.lineTo(cx - 10 * u, cy + 16 * u); path.close()
                c.drawPath(path, p)
            }
            Kind.FLAG -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 5 * u; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
                c.drawLine(cx - 12 * u, cy - 17 * u, cx - 12 * u, cy + 18 * u, p)
                path.reset(); path.moveTo(cx - 12 * u, cy - 16 * u); path.lineTo(cx + 14 * u, cy - 16 * u)
                path.lineTo(cx + 8 * u, cy - 7 * u); path.lineTo(cx + 14 * u, cy + 2 * u); path.lineTo(cx - 12 * u, cy + 2 * u)
                c.drawPath(path, p)
            }
            Kind.CLOSE -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 5 * u; p.strokeCap = Paint.Cap.ROUND
                c.drawLine(cx - 12 * u, cy - 12 * u, cx + 12 * u, cy + 12 * u, p)
                c.drawLine(cx + 12 * u, cy - 12 * u, cx - 12 * u, cy + 12 * u, p)
            }
            Kind.RESET -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 5 * u; p.strokeCap = Paint.Cap.ROUND
                c.drawArc(RectF(cx - 15 * u, cy - 15 * u, cx + 15 * u, cy + 15 * u), -60f, 300f, false, p)
                p.style = Paint.Style.FILL
                path.reset(); path.moveTo(cx + 4 * u, cy - 22 * u); path.lineTo(cx + 15 * u, cy - 13 * u); path.lineTo(cx + 2 * u, cy - 8 * u); path.close()
                c.drawPath(path, p)
            }
        }
    }
}

/**
 * Contenedor que se puede deslizar hacia un lado para descartarlo, como una notificación del panel.
 * Si no se puede descartar, se resiste un poco y vuelve a su sitio.
 */
class SwipeDismissFrame(context: Context) : android.widget.FrameLayout(context) {
    /** Vista que se mueve con el dedo (por defecto, este mismo contenedor). */
    var target: View = this
    var canDismiss: () -> Boolean = { true }
    var onDismiss: (Int) -> Unit = {}
    var onTouched: () -> Unit = {}
    /** Deslizar hacia arriba sobre la tarjeta (cerrar la isla). */
    var onSwipeUp: (() -> Unit)? = null
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f; private var downY = 0f
    private var dragging = false
    private var vt: android.view.VelocityTracker? = null

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; dragging = false
                vt?.recycle(); vt = android.view.VelocityTracker.obtain(); vt?.addMovement(e) }
            MotionEvent.ACTION_MOVE -> {
                vt?.addMovement(e)
                val dx = e.rawX - downX; val dy = e.rawY - downY
                if (!dragging && kotlin.math.abs(dx) > slop * 1.5f && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.6f) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    target.animate().cancel()
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        // Toque sobre una zona sin botones: los eventos llegan aquí directamente (sin pasar por la intercepción)
        if (!dragging) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    vt?.recycle(); vt = android.view.VelocityTracker.obtain(); vt?.addMovement(e)
                    onTouched()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(e)
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (kotlin.math.abs(dx) > slop * 1.5f && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.6f) {
                        dragging = true
                        parent?.requestDisallowInterceptTouchEvent(true)
                        target.animate().cancel()
                    } else return true
                }
                MotionEvent.ACTION_UP -> {
                    vt?.recycle(); vt = null
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (kotlin.math.abs(dx) < slop && kotlin.math.abs(dy) < slop) performClick()
                    else if (dy < -slop * 4 && kotlin.math.abs(dy) > kotlin.math.abs(dx)) onSwipeUp?.invoke()
                    return true
                }
                else -> { vt?.recycle(); vt = null; return true }
            }
        }
        vt?.addMovement(e)
        onTouched()
        val dx = e.rawX - downX
        val w = max(1, target.width).toFloat()
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (canDismiss()) {
                    target.translationX = dx
                    target.alpha = (1f - kotlin.math.abs(dx) / (w * 1.1f)).coerceIn(0.15f, 1f)
                } else target.translationX = dx * 0.12f   // se resiste
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                vt?.computeCurrentVelocity(1000)
                val vx = vt?.xVelocity ?: 0f
                vt?.recycle(); vt = null
                val fling = kotlin.math.abs(vx) > 1200 && kotlin.math.sign(vx) == kotlin.math.sign(dx)
                if (canDismiss() && e.actionMasked == MotionEvent.ACTION_UP && (kotlin.math.abs(dx) > w * 0.38f || fling)) {
                    val dir = if (dx >= 0) 1 else -1
                    target.animate().translationX(dir * w * 1.15f).alpha(0f).setDuration(170)
                        .withEndAction { onDismiss(dir) }.start()
                } else {
                    target.animate().translationX(0f).alpha(1f).setDuration(220)
                        .setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
                }
            }
        }
        return true
    }
}


/** Ícono de copiar (dos hojas superpuestas) sobre un círculo opcional. */
class CopyGlyph(context: Context) : View(context) {
    var color = 0xFFFFFFFF.toInt()
    var bg = 0
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val s = min(width, height).toFloat()
        val cx = width / 2f; val cy = height / 2f
        if (bg != 0) { p.style = Paint.Style.FILL; p.color = bg; c.drawCircle(cx, cy, s / 2f, p) }
        val u = s / 100f
        p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = 6 * u
        p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
        val r = 6 * u
        // Hoja de atrás
        c.drawRoundRect(RectF(cx - 20 * u, cy - 22 * u, cx + 6 * u, cy + 10 * u), r, r, p)
        // Hoja de adelante (rellena del color del fondo para que tape a la de atrás)
        if (bg != 0) { p.style = Paint.Style.FILL; p.color = bg
            c.drawRoundRect(RectF(cx - 6 * u, cy - 10 * u, cx + 20 * u, cy + 22 * u), r, r, p) }
        p.style = Paint.Style.STROKE; p.color = color
        c.drawRoundRect(RectF(cx - 6 * u, cy - 10 * u, cx + 20 * u, cy + 22 * u), r, r, p)
    }
}
