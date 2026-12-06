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
import kotlin.math.min
import kotlin.math.max

/** Intervalo de cuadro para animaciones suaves pero ahorrativas (~30 cuadros por segundo). */
const val FRAME_30 = 33L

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
        val live = playing && AudioLevels.fresh()
        for (i in 0 until n) {
            val amp = when {
                live -> 0.18f + 0.82f * AudioLevels.levels[i]          // al ritmo real de la música (opcional)
                playing -> 0.25f + 0.75f * abs(sin(t * speeds[i] / 3f + phases[i]))
                else -> 0.18f
            }
            val bh = (h * amp).coerceAtLeast(bw)
            val x = i * (bw + gap)
            rect.set(x, (h - bh) / 2f, x + bw, (h + bh) / 2f)
            canvas.drawRoundRect(rect, bw / 2f, bw / 2f, paint)
        }
        if (playing && isAttachedToWindow) postInvalidateDelayed(FRAME_30)   // 30 cuadros/s bastan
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
    var strokeDp = 4f
        set(v) { field = v; wave.strokeWidth = v * d; rest.strokeWidth = v * d }
    var amplitudeDp = 3.2f
    var wavelengthDp = 20f
    var thumbW = 4f
    var thumbH = 22f
    var restAlpha = 70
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
        val wl = wavelengthDp * d
        val a = amplitudeDp * d * amp
        rest.alpha = restAlpha
        path.reset()
        path.moveTo(pad, cy)
        var px = pad
        while (px <= x) {
            path.lineTo(px, cy + a * sin(((px - pad) / wl - t * 0.9f) * 2f * Math.PI.toFloat()))
            px += 2f
        }
        canvas.drawPath(path, wave)
        if (x + (thumbW + 4f) * d < width - pad) canvas.drawLine(x + (thumbW + 4f) * d, cy, width - pad, cy, rest)
        rect.set(x - thumbW / 2f * d, cy - thumbH / 2f * d, x + thumbW / 2f * d, cy + thumbH / 2f * d)
        canvas.drawRoundRect(rect, thumbW / 2f * d, thumbW / 2f * d, thumb)
        if (isAttachedToWindow && (playing || abs(amp - target) > 0.01f)) postInvalidateDelayed(FRAME_30)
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

/** Anillo de luz que rodea el hueco de la cámara cuando llega una notificación. */
class RingView(context: Context) : View(context) {
    private val d = context.resources.displayMetrics.density
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        maskFilter = android.graphics.BlurMaskFilter(7f * d, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val shape = android.graphics.Path()
    private val seg = android.graphics.Path()
    private val pm = android.graphics.PathMeasure()
    private var startNs = 0L
    private var totalMs = 2500L
    private var running = false
    var thicknessDp = 3f
    var onEnd: (() -> Unit)? = null

    init { if (android.os.Build.VERSION.SDK_INT < 28) setLayerType(LAYER_TYPE_SOFTWARE, null) }

    /** hole: rectángulo del hueco en coordenadas de esta vista. */
    fun play(color: Int, hole: RectF, circle: Boolean, durationMs: Long, corner: Float = hole.height() / 2f, gapPx: Float = 3f * d) {
        glow.color = color; line.color = color
        val gap = gapPx
        val r = RectF(hole.left - gap, hole.top - gap, hole.right + gap, hole.bottom + gap)
        shape.reset()
        if (circle) {
            // Empieza arriba y gira en sentido horario
            shape.addArc(r, -90f, 359.9f)
        } else {
            // Contorno de la píldora que arranca arriba al centro y gira en sentido horario
            val cr = (corner + gap).coerceAtMost(min(r.width(), r.height()) / 2f)
            val cx = r.centerX()
            shape.moveTo(cx, r.top)
            shape.lineTo(r.right - cr, r.top)
            shape.arcTo(RectF(r.right - 2 * cr, r.top, r.right, r.top + 2 * cr), -90f, 90f)
            shape.lineTo(r.right, r.bottom - cr)
            shape.arcTo(RectF(r.right - 2 * cr, r.bottom - 2 * cr, r.right, r.bottom), 0f, 90f)
            shape.lineTo(r.left + cr, r.bottom)
            shape.arcTo(RectF(r.left, r.bottom - 2 * cr, r.left + 2 * cr, r.bottom), 90f, 90f)
            shape.lineTo(r.left, r.top + cr)
            shape.arcTo(RectF(r.left, r.top, r.left + 2 * cr, r.top + 2 * cr), 180f, 90f)
            shape.lineTo(cx, r.top)
        }
        pm.setPath(shape, false)
        totalMs = durationMs
        startNs = System.nanoTime()
        running = true
        alpha = 1f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!running) return
        val t = ((System.nanoTime() - startNs) / 1_000_000f) / totalMs
        if (t >= 1f) { running = false; onEnd?.invoke(); return }
        val len = pm.length
        val sweepEnd = 0.22f
        val fadeStart = 0.82f
        val sw = thicknessDp * d
        var a = 1f
        var width = sw
        seg.reset()
        if (t < sweepEnd) {
            // 1) El anillo se dibuja girando alrededor de la cámara
            val p = t / sweepEnd
            val eased = 1f - (1f - p) * (1f - p) * (1f - p)
            pm.getSegment(0f, len * eased, seg, true)
        } else {
            // 2) Late suavemente  3) se apaga
            pm.getSegment(0f, len, seg, true)
            val pulse = sin(((t - sweepEnd) / (fadeStart - sweepEnd)) * Math.PI.toFloat() * 4f)
            width = sw * (1f + 0.35f * abs(pulse))
            if (t > fadeStart) a = 1f - (t - fadeStart) / (1f - fadeStart)
        }
        glow.strokeWidth = width * 2.6f
        glow.alpha = (190 * a).toInt()
        line.strokeWidth = width
        line.alpha = (255 * a).toInt()
        canvas.drawPath(seg, glow)
        canvas.drawPath(seg, line)
        postInvalidateOnAnimation()
    }
}

/** Color representativo del ícono de una app (el tono más vivo). */
fun iconColor(d: android.graphics.drawable.Drawable): Int? {
    return try {
        val size = 32
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        d.setBounds(0, 0, size, size)
        d.draw(c)
        val hsv = FloatArray(3)
        var best = -1f
        var bestColor = 0
        val hist = HashMap<Int, Float>()
        for (y in 0 until size) for (x in 0 until size) {
            val px = b.getPixel(x, y)
            if (Color.alpha(px) < 200) continue
            Color.colorToHSV(px, hsv)
            val score = hsv[1] * hsv[2]
            if (score < 0.25f) continue
            val bucket = (hsv[0] / 20f).toInt()
            hist[bucket] = (hist[bucket] ?: 0f) + score
        }
        val top = hist.maxByOrNull { it.value } ?: return null
        for (y in 0 until size) for (x in 0 until size) {
            val px = b.getPixel(x, y)
            if (Color.alpha(px) < 200) continue
            Color.colorToHSV(px, hsv)
            if ((hsv[0] / 20f).toInt() != top.key) continue
            val score = hsv[1] * hsv[2]
            if (score > best) { best = score; bestColor = px }
        }
        Color.colorToHSV(bestColor, hsv)
        hsv[1] = hsv[1].coerceIn(0.5f, 1f); hsv[2] = hsv[2].coerceIn(0.9f, 1f)
        Color.HSVToColor(hsv)
    } catch (_: Exception) { null }
}

/** Íconos dibujados a mano, nítidos a cualquier tamaño (estilo Material). */
class GlyphView(context: Context, var kind: Kind) : View(context) {
    enum class Kind { PLAY, PAUSE, PREV, NEXT, CAST, HEADPHONES, PHONE }
    var color: Int = Color.WHITE
        set(v) { field = v; paint.color = v; stroke.color = v; invalidate() }
    private val d = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        pathEffect = android.graphics.CornerPathEffect(1.6f * d)
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f * d; strokeCap = Paint.Cap.ROUND
    }
    private val p = android.graphics.Path()
    private val r = RectF()

    fun set(k: Kind) { if (kind != k) { kind = k; invalidate() } }

    override fun onDraw(canvas: Canvas) {
        val s = min(width, height).toFloat() - paddingLeft * 2
        val ox = (width - s) / 2f
        val oy = (height - s) / 2f
        fun X(f: Float) = ox + s * f
        fun Y(f: Float) = oy + s * f
        p.reset()
        when (kind) {
            Kind.PLAY -> {
                p.moveTo(X(0.30f), Y(0.20f)); p.lineTo(X(0.82f), Y(0.50f)); p.lineTo(X(0.30f), Y(0.80f)); p.close()
                canvas.drawPath(p, paint)
            }
            Kind.PAUSE -> {
                r.set(X(0.26f), Y(0.20f), X(0.42f), Y(0.80f)); canvas.drawRoundRect(r, 1.5f * d, 1.5f * d, paint)
                r.set(X(0.58f), Y(0.20f), X(0.74f), Y(0.80f)); canvas.drawRoundRect(r, 1.5f * d, 1.5f * d, paint)
            }
            Kind.PREV -> {
                r.set(X(0.24f), Y(0.24f), X(0.34f), Y(0.76f)); canvas.drawRoundRect(r, d, d, paint)
                p.moveTo(X(0.78f), Y(0.24f)); p.lineTo(X(0.38f), Y(0.50f)); p.lineTo(X(0.78f), Y(0.76f)); p.close()
                stroke.strokeWidth = 2.2f * d; stroke.style = Paint.Style.STROKE
                canvas.drawPath(p, stroke)
            }
            Kind.NEXT -> {
                r.set(X(0.66f), Y(0.24f), X(0.76f), Y(0.76f)); canvas.drawRoundRect(r, d, d, paint)
                p.moveTo(X(0.22f), Y(0.24f)); p.lineTo(X(0.62f), Y(0.50f)); p.lineTo(X(0.22f), Y(0.76f)); p.close()
                stroke.strokeWidth = 2.2f * d; stroke.style = Paint.Style.STROKE
                canvas.drawPath(p, stroke)
            }
            Kind.HEADPHONES -> {
                stroke.strokeWidth = 2.1f * d; stroke.style = Paint.Style.STROKE
                r.set(X(0.16f), Y(0.14f), X(0.84f), Y(0.82f))
                canvas.drawArc(r, 180f, 180f, false, stroke)
                p.moveTo(X(0.16f), Y(0.48f)); p.lineTo(X(0.16f), Y(0.74f)); canvas.drawPath(p, stroke)
                p.reset(); p.moveTo(X(0.84f), Y(0.48f)); p.lineTo(X(0.84f), Y(0.74f)); canvas.drawPath(p, stroke)
                r.set(X(0.12f), Y(0.52f), X(0.36f), Y(0.86f)); canvas.drawRoundRect(r, 2.5f * d, 2.5f * d, paint)
                r.set(X(0.64f), Y(0.52f), X(0.88f), Y(0.86f)); canvas.drawRoundRect(r, 2.5f * d, 2.5f * d, paint)
            }
            Kind.PHONE -> {
                stroke.strokeWidth = 2f * d; stroke.style = Paint.Style.STROKE
                r.set(X(0.28f), Y(0.10f), X(0.72f), Y(0.90f)); canvas.drawRoundRect(r, 3f * d, 3f * d, stroke)
                r.set(X(0.42f), Y(0.76f), X(0.58f), Y(0.80f)); canvas.drawRoundRect(r, d, d, paint)
            }
            Kind.CAST -> {
                stroke.strokeWidth = 1.9f * d
                p.moveTo(X(0.14f), Y(0.36f)); p.lineTo(X(0.14f), Y(0.26f)); p.lineTo(X(0.86f), Y(0.26f))
                p.lineTo(X(0.86f), Y(0.76f)); p.lineTo(X(0.58f), Y(0.76f))
                canvas.drawPath(p, stroke)
                r.set(X(0.14f) - s * 0.30f, Y(0.76f) - s * 0.30f, X(0.14f) + s * 0.30f, Y(0.76f) + s * 0.30f)
                canvas.drawArc(r, -90f, 90f, false, stroke)
                r.set(X(0.14f) - s * 0.17f, Y(0.76f) - s * 0.17f, X(0.14f) + s * 0.17f, Y(0.76f) + s * 0.17f)
                canvas.drawArc(r, -90f, 90f, false, stroke)
                canvas.drawCircle(X(0.16f), Y(0.74f), 1.8f * d, paint)
            }
        }
    }
}

/** Tono pastel tomado de la portada, como hace el reproductor del sistema. */
fun Bitmap.pastel(): Int? {
    val base = iconColor(android.graphics.drawable.BitmapDrawable(null as android.content.res.Resources?, this)) ?: return null
    val hsv = FloatArray(3)
    Color.colorToHSV(base, hsv)
    hsv[1] = 0.26f; hsv[2] = 0.97f
    return Color.HSVToColor(hsv)
}

/** Ícono rodeado por un anillo de progreso (estilo HyperOS): se vacía mientras corre el temporizador. */
class ProgressRingIcon(context: Context) : android.widget.FrameLayout(context) {
    val icon = android.widget.ImageView(context).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
    var fraction = -1f          // -1 = sin anillo de progreso, -2 = girando (aún sin datos)
        set(v) { field = v; invalidate() }
    var color: Int = Color.WHITE
        set(v) { field = v; arc.color = v; track.color = v; track.alpha = 40; invalidate() }
    private val d = context.resources.displayMetrics.density
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; strokeCap = Paint.Cap.ROUND }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * d; alpha = 40 }
    private val t0 = System.nanoTime()
    private val r = RectF()

    init {
        setWillNotDraw(false)
        val pad = (4.5f * d).toInt()
        addView(icon, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { setMargins(pad, pad, pad, pad) })
        icon.roundCorners(999f)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (fraction == -1f) return
        val s = arc.strokeWidth / 2f + 0.5f
        r.set(s, s, width - s, height - s)
        canvas.drawArc(r, 0f, 360f, false, track)
        if (fraction == -2f) {
            val t = (System.nanoTime() - t0) / 1_000_000_000f
            canvas.drawArc(r, (t * 300f) % 360f, 90f, false, arc)
            postInvalidateOnAnimation()
        } else canvas.drawArc(r, -90f, 360f * fraction.coerceIn(0f, 1f), false, arc)
    }
}

/**
 * Contorno permanente de la cámara mientras corre el reloj:
 * temporizador = el anillo se va borrando hasta desaparecer al terminar;
 * cronómetro = una estela de luz que da una vuelta por minuto, como un segundero.
 */
class TimerRingView(context: Context) : View(context) {
    private val d = context.resources.displayMetrics.density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
        maskFilter = android.graphics.BlurMaskFilter(3f * d, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val shape = android.graphics.Path()
    private val seg = android.graphics.Path()
    private val pm = android.graphics.PathMeasure()
    private var endMs = 0L
    private var totalMs = 1L
    private var startMs = 0L
    private var countdown = true
    private var active = false
    var thicknessDp = 3f

    init { if (android.os.Build.VERSION.SDK_INT < 28) setLayerType(LAYER_TYPE_SOFTWARE, null) }

    fun setShape(hole: RectF, circle: Boolean, corner: Float) {
        val gap = 3f * d
        val r = RectF(hole.left - gap, hole.top - gap, hole.right + gap, hole.bottom + gap)
        shape.reset()
        if (circle) shape.addArc(r, -90f, 359.9f)
        else {
            val cr = (corner + gap).coerceAtMost(min(r.width(), r.height()) / 2f)
            val cx = r.centerX()
            shape.moveTo(cx, r.top); shape.lineTo(r.right - cr, r.top)
            shape.arcTo(RectF(r.right - 2 * cr, r.top, r.right, r.top + 2 * cr), -90f, 90f)
            shape.lineTo(r.right, r.bottom - cr)
            shape.arcTo(RectF(r.right - 2 * cr, r.bottom - 2 * cr, r.right, r.bottom), 0f, 90f)
            shape.lineTo(r.left + cr, r.bottom)
            shape.arcTo(RectF(r.left, r.bottom - 2 * cr, r.left + 2 * cr, r.bottom), 90f, 90f)
            shape.lineTo(r.left, r.top + cr)
            shape.arcTo(RectF(r.left, r.top, r.left + 2 * cr, r.top + 2 * cr), 180f, 90f)
            shape.lineTo(cx, r.top)
        }
        pm.setPath(shape, false)
        invalidate()
    }

    fun timer(color: Int, endWallMs: Long, totalMs: Long) {
        provider = null; none = false
        setColor(color); countdown = true; endMs = endWallMs; this.totalMs = max(totalMs, 1L); start()
    }

    fun stopwatch(color: Int, startWallMs: Long) {
        provider = null; none = false
        setColor(color); countdown = false; startMs = startWallMs; start()
    }

    private var provider: (() -> Float)? = null
    private var none = false               // página sin progreso: solo tramos

    // Tramos de página (uno por página; el activo brilla más)
    private var segCount = 0
    private var segActive = 0
    private var segColor = Color.WHITE
    private var segFractions: List<() -> Float> = emptyList()
    private var segMix = 0f
    private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    /**
     * Tramos fijos, uno por página. Cada tramo muestra el avance de su página:
     * el actual en el color de la app, los demás en blanco semitenue.
     */
    fun segments(active: Int, color: Int, fractions: List<() -> Float>) {
        segCount = fractions.size; segActive = active; segColor = color; segFractions = fractions
        start()
    }

    fun clearSegments() { segCount = 0; segFractions = emptyList(); invalidate() }

    /** Página sin progreso (un mensaje, una llamada): el contorno solo muestra los tramos. */
    fun noProgress() { provider = null; none = true; countdown = false; start() }

    /** Se va llenando según el avance que entrega [f] (0 a 1), leído en cada cuadro. */
    fun progress(color: Int, f: () -> Float) {
        none = false
        setColor(color); countdown = false; provider = f; start()
    }

    fun stop() { active = false; provider = null; none = false; segCount = 0; segMix = 0f; visibility = GONE }

    private fun setColor(c: Int) { track.color = c; line.color = c; glow.color = c }
    private fun start() { if (!active) { active = true; visibility = VISIBLE }; invalidate() }

    override fun onDraw(canvas: Canvas) {
        if (!active) return
        val len = pm.length
        if (len <= 0f) return
        val sw = thicknessDp * d
        line.strokeWidth = sw; glow.strokeWidth = sw * 1.6f; track.strokeWidth = sw
        val now = System.currentTimeMillis()
        val target = if (segCount > 1) 1f else 0f
        segMix += (target - segMix) * 0.16f
        if (abs(segMix - target) < 0.01f) segMix = target
        // El progreso se desvanece mientras se ven los tramos
        val progAlpha = if (none || segCount > 1) 0f else 1f - segMix
        val layer = if (progAlpha < 1f) canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (255 * progAlpha).toInt()) else -1
        seg.reset()
        val prov = provider
        if (none) {
            // sin progreso: nada aquí, solo tramos
        } else if (prov != null) {
            val f = prov().coerceIn(0f, 1f)
            track.alpha = 45
            canvas.drawPath(shape, track)
            if (f > 0f) {
                pm.getSegment(0f, len * f, seg, true)
                glow.alpha = 60; line.alpha = 235
                canvas.drawPath(seg, glow)
                canvas.drawPath(seg, line)
            }
        } else if (countdown) {
            val f = ((endMs - now).toFloat() / totalMs).coerceIn(0f, 1f)
            track.alpha = 45
            canvas.drawPath(shape, track)
            if (f > 0f) {
                // Lo que queda se recorta desde el inicio, como una cuenta regresiva
                pm.getSegment(len * (1f - f), len, seg, true)
                glow.alpha = 70; line.alpha = 235
                canvas.drawPath(seg, glow)
                canvas.drawPath(seg, line)
            }
        } else {
            val p = ((now - startMs) % 60_000L) / 60_000f
            track.alpha = 40
            canvas.drawPath(shape, track)
            val tail = len * 0.18f
            val head = len * p
            // Estela que se desvanece detrás de la cabeza
            for (i in 0 until 6) {
                val a = head - tail * i / 6f
                val b = head - tail * (i + 1) / 6f
                seg.reset()
                if (b >= 0) pm.getSegment(b, a, seg, true)
                else { pm.getSegment(0f, a.coerceAtLeast(0f), seg, true); pm.getSegment(len + b, len, seg, true) }
                line.alpha = (255 * (1f - i / 6f)).toInt()
                canvas.drawPath(seg, line)
            }
            glow.alpha = 90
            seg.reset(); pm.getSegment((head - len * 0.03f).coerceAtLeast(0f), head, seg, true)
            canvas.drawPath(seg, glow)
        }
        if (layer >= 0) canvas.restoreToCount(layer)
        // Tramos: uno por página, con separación; el de la página actual en color y más grueso
        if (segCount > 1) {
            val gap = 7f * d
            val span = len / segCount
            for (i in 0 until segCount) {
                val a = i * span + gap / 2f
                val b = (i + 1) * span - gap / 2f
                val on = i == segActive
                val f = segFractions.getOrNull(i)?.invoke()?.coerceIn(0f, 1f) ?: 1f
                segPaint.strokeWidth = sw * (if (on) 1.2f else 1f)
                segPaint.color = if (on) segColor else Color.WHITE
                // pista del tramo
                seg.reset(); pm.getSegment(a, b, seg, true)
                segPaint.alpha = if (on) 55 else 40
                canvas.drawPath(seg, segPaint)
                // avance de esa página
                if (f > 0f) {
                    seg.reset(); pm.getSegment(a, a + (b - a) * f, seg, true)
                    segPaint.alpha = if (on) 255 else 140
                    canvas.drawPath(seg, segPaint)
                }
            }
        }
        // Solo se anima rápido lo que se mueve (la estela del cronómetro o una transición);
        // el resto (batería, avance de canción, temporizador) cambia lento: basta redibujar a menudo pero sin prisa
        val moving = (!countdown && prov == null && !none && segCount <= 1) || abs(segMix - target) > 0.01f
        if (isAttachedToWindow && visibility == VISIBLE && alpha > 0f) postInvalidateDelayed(if (moving) FRAME_30 else 250L)
    }
}

/**
 * Huella del contenido de una imagen. Algunas apps (por ejemplo X) vuelven a mandar la misma
 * portada como una imagen nueva cada segundo; así se sabe si de verdad cambió.
 */
private var fpLastId = Int.MIN_VALUE
private var fpLastValue = 0L
fun Bitmap.fingerprint(): Long {
    if (generationId == fpLastId) return fpLastValue
    val v = try {
        val small = Bitmap.createScaledBitmap(this, 8, 8, true)
        var h = 1125899906842597L
        for (y in 0 until 8) for (x in 0 until 8) {
            val c = small.getPixel(x, y)
            // Se redondea cada color para ignorar diferencias mínimas de compresión
            val q = (((c shr 16) and 0xFF) / 32 shl 6) or (((c shr 8) and 0xFF) / 32 shl 3) or ((c and 0xFF) / 32)
            h = 31 * h + q
        }
        if (small !== this) small.recycle()
        h
    } catch (_: Exception) { generationId.toLong() }
    fpLastId = generationId; fpLastValue = v
    return v
}
