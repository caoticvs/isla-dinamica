package com.caoticvs.isla

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.app.KeyguardManager
import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.animation.OvershootInterpolator
import android.widget.Chronometer
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Dibuja y anima la isla. */
class IslandController(private val ctx: AccessibilityService) {

    private enum class Mode { HIDDEN, IDLE, COMPACT, PEEK, EXPANDED }

    /** Lo que se está mostrando: un aviso/actividad o la música. */
    private data class Show(val key: String, val type: ItemType, val item: IslandItem?, val media: MediaInfo?)

    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val prefs = Prefs(ctx)
    private val h = Handler(Looper.getMainLooper())

    private lateinit var win: FrameLayout
    private lateinit var touch: View
    private lateinit var tlp: WindowManager.LayoutParams
    private lateinit var root: FrameLayout
    private lateinit var lp: WindowManager.LayoutParams
    private val bg = GradientDrawable()

    private var mode = Mode.HIDDEN
    private var shownKey: String? = null
    private var shown: Show? = null
    private var content: View? = null
    private var updater: (() -> Unit)? = null
    private var anim: ValueAnimator? = null
    private var curW = 0
    private var curH = 0
    private var curR = 0f

    private var transientKey: String? = null
    private var transientDeadline = 0L
    private var lastTouch = 0L
    private var pinnedKey: String? = null
    private val dismissed = HashSet<String>()
    private var lastPlayingAt = 0L
    private var landscape = false
    private var focusable = false
    private var replyField: EditText? = null

    private val busListener: () -> Unit = { render() }
    private var screenOn = true

    private var shadeOpen = false

    /** Panel de notificaciones abierto: la isla y sus contornos se desvanecen y dejan de recibir toques. */
    fun setShadeOpen(open: Boolean) {
        if (open == shadeOpen || !::win.isInitialized) return
        shadeOpen = open
        val a = if (open) 0f else 1f
        val d = if (open) 220L else 380L
        // Se encoge hacia la cámara y se desvanece (como al cerrar una notificación); al volver, crece con un rebote
        win.pivotX = win.width / 2f
        win.pivotY = curH / 2f
        win.animate().cancel()
        if (open) {
            win.animate().alpha(0f).scaleX(0.55f).scaleY(0.4f).setDuration(d)
                .setInterpolator(android.view.animation.PathInterpolator(0.3f, 0f, 0.8f, 0.15f)).start()
        } else {
            win.scaleX = 0.8f; win.scaleY = 0.75f
            win.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(d)
                .setInterpolator(android.view.animation.PathInterpolator(0.25f, 0.9f, 0.35f, 1.02f)).start()
        }
        if (::timerRing.isInitialized) timerRing.animate().alpha(a).setDuration(d).withEndAction { timerRing.invalidate() }.start()
        if (::ringView.isInitialized) ringView.animate().alpha(a).setDuration(d).start()
        if (open) {
            if (mode == Mode.EXPANDED) collapse()
            updateTouchWindow(Mode.HIDDEN, 1, 1)
        } else {
            timerRing.tag = null
            render(force = true)
        }
    }

    /** La pantalla se apagó o se encendió: se pausa todo el trabajo de fondo mientras está apagada. */
    fun setScreenOn(on: Boolean) {
        if (on == screenOn) return
        screenOn = on
        h.removeCallbacks(ticker)
        if (on) { h.post(ticker); render(force = true) }
        else { AudioLevels.want(false); if (::timerRing.isInitialized) { timerRing.stop(); timerRingSig = ""; pagesSig = "" } }
    }
    private lateinit var ringView: RingView
    private lateinit var ringLp: WindowManager.LayoutParams
    private lateinit var timerRing: TimerRingView
    private lateinit var timerLp: WindowManager.LayoutParams
    private var timerRingSig = ""
    private val iconColors = HashMap<String, Int>()

    /** Libera cachés que se pueden volver a crear (íconos de sitios en memoria, colores calculados). */
    fun trimMemory() {
        iconColors.clear()
        SiteIcons.trimMemory()
    }
    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        applyGeometry(); render(force = true); updateTimerRing()
    }
    private val ticker = object : Runnable {
        override fun run() {
            if (!screenOn) return                       // con la pantalla apagada no se revisa nada
            tick()
            h.postDelayed(this, if (mode == Mode.EXPANDED) 500L else 1000L)
        }
    }

    // ------------------------------------------------------------ util

    private val density get() = ctx.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density + 0.5f).toInt()
    private fun dpf(v: Float): Float = v * density
    private val screenW: Int
        get() = if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.width()
        else ctx.resources.displayMetrics.widthPixels

    private val wideW get() = min(screenW - dp(20), dp(430))
    private val screenH: Int
        get() = if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.height()
        else ctx.resources.displayMetrics.heightPixels
    /** Alto fijo del lienzo de dibujo (nunca cambia mientras se anima). */
    private val canvasH get() = (screenH * 0.85f).toInt()
    private val idleW get() = dp(prefs.widthDp)
    private val idleH get() = dp(prefs.heightDp)
    /** Ancho compacto: nunca menos que la cámara + un elemento y un respiro a cada lado. */
    private val compactW: Int
        get() {
            val user = dp(prefs.widthDp + prefs.compactExtraDp)
            val holeW = cameraHole()?.first?.width()?.toInt() ?: dp(22)
            val vpad = max(dp(5), (compactH * 0.16f).toInt())
            val inner = compactH - vpad * 2
            val side = max(dp(6), (compactH * 0.2f).toInt()) + max(inner, dp(34)) + dp(6)
            return min(max(user, holeW + side * 2), wideW)
        }
    private val compactH get() = max(idleH, dp(28))

    // ------------------------------------------------------------ anillo de la cámara

    /**
     * Hueco físico de la cámara según el sistema. Los píxeles dentro del hueco no existen,
     * así que cualquier contorno debe dibujarse por fuera de esta medida.
     */
    private fun systemHole(): android.graphics.RectF? {
        if (Build.VERSION.SDK_INT < 30) return null
        try {
            val cut = wm.currentWindowMetrics.windowInsets.displayCutout ?: return null
            if (Build.VERSION.SDK_INT >= 31) {
                val path = cut.cutoutPath
                if (path != null && !path.isEmpty) {
                    val b = android.graphics.RectF()
                    @Suppress("DEPRECATION")
                    path.computeBounds(b, true)
                    if (b.width() > 0) return b
                }
            }
            val r = cut.boundingRectTop
            if (!r.isEmpty) {
                val size = min(r.width(), r.height()).toFloat()
                return android.graphics.RectF(r.exactCenterX() - size / 2, r.bottom - size, r.exactCenterX() + size / 2, r.bottom.toFloat())
            }
        } catch (_: Exception) { }
        return null
    }

    /** Círculo de la cámara: hueco del sistema + el ajuste fino del usuario. */
    private fun cameraHole(): Pair<android.graphics.RectF, Boolean>? {
        val h = systemHole() ?: return null
        val base = min(h.width(), h.height())
        val dia = max(dp(8).toFloat(), base + dp(prefs.i(Prefs.CAM_ADJ, 0)))
        val cx = h.centerX(); val cy = h.centerY()
        return Pair(android.graphics.RectF(cx - dia / 2, cy - dia / 2, cx + dia / 2, cy + dia / 2), true)
    }

    /** Forma actual de la isla en pantalla. */
    private fun islandRect(): android.graphics.RectF {
        val cx = screenW / 2f + lp.x
        val w = if (curW > 1) curW else idleW
        val h = if (curH > 1) curH else idleH
        return android.graphics.RectF(cx - w / 2f, lp.y.toFloat(), cx + w / 2f, (lp.y + h).toFloat())
    }

    private fun ringColorFor(pkg: String): Int {
        val custom = prefs.sp.getInt("ring_$pkg", 0)
        if (custom != 0) return custom
        if (prefs.b(Prefs.F_RING_AUTO)) {
            iconColors[pkg]?.let { return it }
            val c = appIcon(pkg)?.let { iconColor(it) }
            if (c != null) { iconColors[pkg] = c; return c }
        }
        return baseAccent()
    }

    fun ring(pkg: String) {
        if (!::ringView.isInitialized) return
        // Si la isla se ve, el anillo la abraza; si está oculta, abraza el hueco de la cámara
        val islandVisible = root.visibility == View.VISIBLE && root.alpha > 0.05f
        val shape: android.graphics.RectF
        val circle: Boolean
        val corner: Float
        val hole = cameraHole()
        if (islandVisible || hole == null) {
            shape = islandRect(); circle = false
            corner = if (curR > 0f) curR else shape.height() / 2f
        } else {
            shape = hole.first; circle = hole.second; corner = shape.height() / 2f
        }
        val m = dp(22)
        ringLp.x = (shape.left - m).toInt()
        ringLp.y = (shape.top - m).toInt()
        ringLp.width = shape.width().toInt() + m * 2
        ringLp.height = shape.height().toInt() + m * 2
        try { wm.updateViewLayout(ringView, ringLp) } catch (_: Exception) { }
        ringView.thicknessDp = prefs.i(Prefs.RING_W, 3).toFloat()
        ringView.visibility = View.VISIBLE
        val hr = android.graphics.RectF(m.toFloat(), m.toFloat(), m + shape.width(), m + shape.height())
        ringView.play(ringColorFor(pkg), hr, circle, max(1800L, prefs.notifSecs * 700L), corner,
            gapPx = if (islandVisible || hole == null) 0f else dpf(3f))
        haptic()
    }

    private var pagesSig = ""

    /**
     * Contorno de la cámara, según la página que se ve en la isla:
     * música/video y descargas = se llena con el avance; temporizador = se borra; cronómetro = estela.
     * Con varias páginas se divide en tramos fijos (uno por página); cada tramo muestra el avance
     * de su página: el actual en color, los demás en blanco semitenue.
     */
    private fun updateTimerRing() {
        if (!::timerRing.isInitialized) return
        // Mientras la isla está abierta, el contorno se esconde; vuelve al cerrarla
        val open = mode == Mode.EXPANDED || mode == Mode.PEEK
        val targetAlpha = if (open || shadeOpen) 0f else 1f
        if (timerRing.alpha != targetAlpha && timerRing.tag != targetAlpha) {
            timerRing.tag = targetAlpha
            timerRing.animate().alpha(targetAlpha).setDuration(if (open) 120 else 260)
                .withEndAction { timerRing.invalidate() }.start()   // reanuda el dibujo al volver a verse
        }
        if (!prefs.b(Prefs.F_TIMER_RING) || hiddenNow()) {
            if (timerRingSig.isNotEmpty()) { timerRing.stop(); timerRingSig = ""; pagesSig = "" }
            return
        }
        val cur = shown
        val item = cur?.item?.let { IslandBus.ongoing[it.key] ?: it }
        val media = cur?.media?.takeIf { prefs.b(Prefs.F_MEDIA) && it.duration > 0 }
        val kind0: String = when {
            item != null && item.type == ItemType.CHARGING -> "battery"
            item != null && item.type == ItemType.TIMER && item.showChrono -> "timer"
            item != null && item.type == ItemType.TIMER && item.pausedMs >= 0 && item.countDown -> "paused"
            media != null -> "media"
            item != null && item.progressMax > 0 -> "dl"
            cur != null -> "none"
            prefs.calibrate -> "cal"
            else -> ""
        }
        val pg = if (mode == Mode.COMPACT || open) pages() else emptyList()
        // Cargando y sin nada más que use el contorno: se llena con el nivel de batería
        val kind = if (IslandBus.charging && (kind0.isEmpty() || (kind0 == "none" && pg.size <= 1))) "battery" else kind0
        if (kind.isEmpty() || (kind == "none" && pg.size <= 1)) {
            if (timerRingSig.isNotEmpty()) { timerRing.stop(); timerRingSig = ""; pagesSig = "" }
            return
        }
        val hole = cameraHole()
        val shape = hole?.first ?: islandRect()
        val circle = hole?.second ?: false
        val color = when (kind) {
            "timer", "paused" -> ORANGE
            "battery" -> GREEN
            "media" -> media?.art?.pastel() ?: baseAccent()
            "dl" -> item?.color?.takeIf { it != 0 && luminance(it) > 0.25 } ?: baseAccent()
            "none" -> when (cur?.type) {
                ItemType.CALL -> GREEN
                ItemType.NOTIFICATION -> ringColorFor(cur.item?.pkg ?: "")
                else -> baseAccent()
            }
            else -> baseAccent()
        }
        val key = when (kind) {
            "timer" -> item!!.key + item.chronoWhen + item.countDown
            "media" -> media!!.pkg
            else -> cur?.key ?: "cal"
        }
        val sig = kind + key + color + shape.toShortString()
        if (sig != timerRingSig) {
            timerRingSig = sig
            val m = dp(14)
            timerLp.x = (shape.left - m).toInt(); timerLp.y = (shape.top - m).toInt()
            timerLp.width = shape.width().toInt() + m * 2; timerLp.height = shape.height().toInt() + m * 2
            try { wm.updateViewLayout(timerRing, timerLp) } catch (_: Exception) { }
            timerRing.thicknessDp = prefs.i(Prefs.RING_W, 3).toFloat()
            timerRing.setShape(android.graphics.RectF(m.toFloat(), m.toFloat(), m + shape.width(), m + shape.height()),
                circle, if (hole == null) (if (curR > 0f) curR else shape.height() / 2f) else shape.height() / 2f)
            when (kind) {
                "timer" -> {
                    if (item!!.countDown) {
                        val remaining = item.chronoWhen - System.currentTimeMillis()
                        val total = timerTotal(item.key, remaining)
                        timerRing.timer(color, item.chronoWhen, total)
                    } else timerRing.stopwatch(color, item.chronoWhen)
                }
                "media" -> {
                    val pkg = media!!.pkg
                    timerRing.progress(color) {
                        val mm = IslandBus.media
                        if (mm == null || mm.pkg != pkg || mm.duration <= 0) 0f
                        else mm.livePosition().toFloat() / mm.duration
                    }
                }
                "dl" -> {
                    val k = item!!.key
                    timerRing.progress(color) {
                        val c = IslandBus.ongoing[k]
                        if (c == null || c.progressMax <= 0) 0f else c.progress.toFloat() / c.progressMax
                    }
                }
                "cal" -> timerRing.progress(color) { 1f }
                "battery" -> timerRing.progress(color) { IslandBus.batteryLevel / 100f }
                "paused" -> {
                    val k = item!!.key
                    timerRing.progress(color) { (IslandBus.ongoing[k] ?: item).let { timerFraction(it) ?: 1f } }
                }
                else -> timerRing.noProgress()
            }
        }
        // Tramos de página
        val active = pg.indexOfFirst { it.key == shownKey }
        val psig = if (pg.size > 1 && active >= 0) pg.joinToString { it.key } + "#" + active + kind else ""
        if (psig != pagesSig) {
            pagesSig = psig
            if (psig.isEmpty()) timerRing.clearSegments()
            else timerRing.segments(active, color, pg.map { pageFraction(it) })
        }
    }

    /** Avance de una página (0 a 1), leído en vivo; 1 si no tiene progreso. */
    private fun pageFraction(sh: Show): () -> Float {
        val m = sh.media
        if (m != null) {
            val pkg = m.pkg
            return { IslandBus.media?.takeIf { it.pkg == pkg && it.duration > 0 }?.let { it.livePosition().toFloat() / it.duration } ?: 0f }
        }
        val it0 = sh.item ?: return { 1f }
        val k = it0.key
        return {
            val c = IslandBus.ongoing[k] ?: it0
            when {
                timerFraction(c) != null -> timerFraction(c)!!
                c.progressMax > 0 -> c.progress.toFloat() / c.progressMax
                else -> 1f
            }
        }
    }

    private fun openShade() {
        if (!prefs.b(Prefs.F_TAP_SHADE)) return
        haptic()
        ctx.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
    }

    /** Espacio arriba para que el texto no quede detrás de la cámara. */
    private fun cameraGap(): Int = idleH + dp(4)

    private fun radiusFor(w: Int, hh: Int, wide: Boolean): Float {
        val maxR = min(w, hh) / 2f
        val base = if (wide) min(dpf(if (mode == Mode.EXPANDED && shown?.type == ItemType.MEDIA) 24f else 30f), maxR) else maxR
        return base * prefs.roundPct / 100f
    }

    private fun haptic() {
        if (!prefs.b(Prefs.F_HAPTIC)) return
        try {
            @Suppress("DEPRECATION")
            val v = ctx.getSystemService(android.content.Context.VIBRATOR_SERVICE) as Vibrator
            v.vibrate(VibrationEffect.createOneShot(18, 120))
        } catch (_: Exception) { }
    }

    // ------------------------------------------------------------ ciclo de vida

    fun start() {
        // Una sola vez: pasar a la animación suave nueva (sin rebote)
        if (!prefs.sp.contains("anim_v2")) {
            prefs.sp.edit().remove(Prefs.BOUNCE).remove(Prefs.ANIM).putBoolean("anim_v2", true).apply()
        }
        // Una sola vez: la posición pasa a ser un ajuste fino respecto de la cámara
        if (!prefs.sp.contains("pos_v3")) {
            prefs.sp.edit().remove(Prefs.X).remove(Prefs.Y).putBoolean("pos_v3", true).apply()
        }
        landscape = ctx.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        bg.setColor(islandColor(mode))
        // La ventana es un lienzo transparente; la isla crece por dentro (sin tironeos al animar)
        win = FrameLayout(ctx).apply { clipChildren = false }
        root = FrameLayout(ctx).apply {
            background = bg
            clipToOutline = true
            clipChildren = true
        }
        win.addView(root, FrameLayout.LayoutParams(idleW, idleH, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        lp = WindowManager.LayoutParams(
            even(screenW), canvasH,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            baseFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            windowAnimations = 0
        }
        curW = idleW; curH = idleH
        // Ventana invisible del tamaño de la isla: recibe los toques sin bloquear la barra de estado
        touch = View(ctx)
        tlp = WindowManager.LayoutParams(
            idleW, idleH,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            baseFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = lp.layoutInDisplayCutoutMode
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            windowAnimations = 0
        }
        setupGestures()
        wm.addView(win, lp)
        wm.addView(touch, tlp)


        ringView = RingView(ctx).apply { visibility = View.GONE }
        ringLp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            baseFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = lp.layoutInDisplayCutoutMode
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            windowAnimations = 0
        }
        ringView.onEnd = { ringView.visibility = View.GONE }
        wm.addView(ringView, ringLp)

        timerRing = TimerRingView(ctx).apply { visibility = View.GONE }
        timerLp = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            baseFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = lp.layoutInDisplayCutoutMode
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            windowAnimations = 0
        }
        wm.addView(timerRing, timerLp)

        applyGeometry()
        IslandBus.listen(busListener)
        prefs.sp.registerOnSharedPreferenceChangeListener(prefListener)
        h.post(ticker)
        render(force = true)
    }

    fun stop() {
        AudioLevels.want(false)
        h.removeCallbacksAndMessages(null)
        IslandBus.unlisten(busListener)
        prefs.sp.unregisterOnSharedPreferenceChangeListener(prefListener)
        anim?.cancel()
        try { wm.removeView(win) } catch (_: Exception) { }
        try { wm.removeView(touch) } catch (_: Exception) { }
        try { wm.removeView(ringView) } catch (_: Exception) { }
        try { wm.removeView(timerRing) } catch (_: Exception) { }
    }

    fun onConfigChanged(c: Configuration) {
        landscape = c.orientation == Configuration.ORIENTATION_LANDSCAPE
        applyGeometry()
        render(force = true)
    }

    private fun baseFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED

    private fun applyGeometry() {
        bg.setColor(islandColor(mode))
        // La isla se centra sola sobre la cámara; los ajustes de posición son un ajuste fino
        val hole = systemHole()
        lp.x = (hole?.let { (it.centerX() - screenW / 2f).toInt() } ?: 0) + dp(prefs.xDp)
        lp.y = (hole?.let { (it.centerY() - compactH / 2f).toInt() } ?: dp(8)) + dp(prefs.yDp)
        lp.width = even(screenW)
        lp.height = canvasH
        if (::tlp.isInitialized) {
            tlp.x = lp.x; tlp.y = lp.y
            try { if (touch.isAttachedToWindow) wm.updateViewLayout(touch, tlp) } catch (_: Exception) { }
        }
        if (prefs.calibrate) bg.setStroke(dp(1), baseAccent()) else bg.setStroke(0, Color.TRANSPARENT)
        safeUpdate()
    }

    private fun safeUpdate() {
        try { if (win.isAttachedToWindow) wm.updateViewLayout(win, lp) } catch (_: Exception) { }
    }

    // ------------------------------------------------------------ decidir qué mostrar

    private fun candidates(): List<Show> {
        val out = ArrayList<Show>()
        IslandBus.ongoing.values.filter { it.type == ItemType.CALL }.forEach { out.add(Show(it.key, it.type, it, null)) }
        IslandBus.ongoing.values.filter { it.type == ItemType.RECORDING || it.type == ItemType.NAV }.forEach { out.add(Show(it.key, it.type, it, null)) }
        val urgentLive = { it: IslandItem -> it.badge.isNotEmpty() || it.showChrono }
        IslandBus.ongoing.values.filter { it.type == ItemType.LIVE && urgentLive(it) }.forEach { out.add(Show(it.key, it.type, it, null)) }
        IslandBus.ongoing.values.filter { it.type == ItemType.TIMER }.forEach { out.add(Show(it.key, it.type, it, null)) }
        val m = IslandBus.media
        if (m != null && prefs.b(Prefs.F_MEDIA)) {
            if (m.playing) lastPlayingAt = SystemClock.elapsedRealtime()
            val recent = m.playing || SystemClock.elapsedRealtime() - lastPlayingAt < PAUSED_LINGER_MS ||
                    (mode == Mode.EXPANDED && shown?.type == ItemType.MEDIA)
            val key = "media:" + m.pkg
            if (recent && key !in dismissed) out.add(Show(key, ItemType.MEDIA, null, m))
        }
        IslandBus.ongoing.values.filter { it.type == ItemType.TORCH }.forEach { out.add(Show(it.key, it.type, it, null)) }
        // Descargas y progresos: una sola página por app (la más reciente)
        IslandBus.ongoing.values.filter { (it.type == ItemType.LIVE && !urgentLive(it)) || it.type == ItemType.PROGRESS }
            .groupBy { it.pkg }.values.map { g -> g.last() }
            .forEach { out.add(Show(it.key, it.type, it, null)) }
        IslandBus.ongoing.values.filter { it.type == ItemType.CHARGING }.forEach { out.add(Show(it.key, it.type, it, null)) }
        if (prefs.b(Prefs.F_RING)) {
            IslandBus.recent.values.reversed().forEach { out.add(Show(it.key, ItemType.NOTIFICATION, it, null)) }
        }
        out.removeAll { it.key in dismissed }
        val p = pinnedKey
        if (p != null) {
            val idx = out.indexOfFirst { it.key == p }
            if (idx > 0) out.add(0, out.removeAt(idx)) else if (idx < 0) pinnedKey = null
        }
        return out
    }

    private fun locked(): Boolean =
        ctx.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /** 0 = isla completa, 1 = solo el anillo de notificaciones, 2 = nada. */
    private fun lockMode(): Int = prefs.i(Prefs.LOCK_MODE, 1)

    private fun hiddenNow(): Boolean {
        if (!prefs.enabled) return true
        if (landscape && prefs.b(Prefs.HIDE_LANDSCAPE)) return true
        if (lockMode() != 0 && locked()) {
            // En modo "solo anillo", al conectar el cargador se ve únicamente la animación de carga
            val charging = IslandBus.transient.firstOrNull()?.type == ItemType.CHARGING
            return !(lockMode() == 1 && charging)
        }
        return false
    }

    /** El anillo de notificación puede verse aunque la isla esté oculta en la pantalla de bloqueo. */
    private fun ringAllowed(): Boolean {
        if (!prefs.enabled) return false
        if (landscape && prefs.b(Prefs.HIDE_LANDSCAPE)) return false
        if (lockMode() == 2 && locked()) return false
        return true
    }

    private fun render(force: Boolean = false) {
        if (!::root.isInitialized) return
        // Modo anillo: la notificación la muestra el sistema; aquí solo iluminamos la cámara
        if (prefs.b(Prefs.F_RING)) {
            while (true) {
                val f = IslandBus.transient.firstOrNull() ?: break
                if (f.type != ItemType.NOTIFICATION) break
                IslandBus.transient.removeFirst()
                if (transientKey == f.key) transientKey = null
                if (ringAllowed()) ring(f.pkg)
                // Queda como página del carrusel para leerla o responderla (no los avisos del sistema)
                if (f.pkg !in SYSTEM_PKGS) {
                    IslandBus.recent.remove(f.key)
                    IslandBus.recent[f.key] = f
                    while (IslandBus.recent.size > MAX_RECENT) IslandBus.recent.remove(IslandBus.recent.keys.first())
                }
            }
        }
        if (hiddenNow()) {
            root.visibility = View.GONE
            if (mode != Mode.HIDDEN) updateTouchWindow(Mode.HIDDEN, 1, 1)
            mode = Mode.HIDDEN
            return
        }
        root.visibility = View.VISIBLE

        // El aviso de paso que toca mostrar
        val t = IslandBus.transient.firstOrNull()
        if (t != null && transientKey != t.key) {
            transientKey = t.key
            transientDeadline = SystemClock.elapsedRealtime() +
                    if (t.type == ItemType.NOTIFICATION) prefs.notifSecs * 1000L else 3000L
        }
        if (t == null) transientKey = null

        val list = candidates()
        val primary: Show? = if (t != null) Show(t.key, t.type, t, null) else list.firstOrNull()

        // Si está expandida, mantenerla mientras exista su contenido
        if (mode == Mode.EXPANDED) {
            val still = shownKey?.let { k ->
                if (k == primary?.key) primary
                else list.firstOrNull { it.key == k }
                    ?: IslandBus.transient.firstOrNull { it.key == k }?.let { Show(it.key, it.type, it, null) }
            }
            if (still != null) {
                shown = still
                if (stackMode && pages().joinToString { it.key } != stackSig) { switchTo(Mode.EXPANDED, still); return }
                updater?.invoke()
                refreshDots(true)
                return
            }
        }

        val targetMode = when {
            primary == null -> Mode.IDLE
            primary.type == ItemType.NOTIFICATION && t != null -> Mode.PEEK
            else -> Mode.COMPACT
        }

        if (!force && targetMode == mode && primary?.key == shownKey && primary?.signature() == shown?.signature()) {
            pendingSig = ""
            shown = primary
            updater?.invoke()
            return
        }
        // Cambios automáticos (no del usuario): esperar a que se asienten antes de animar,
        // así los parpadeos (canción que cambia, actualizaciones de la Play Store) no se notan
        val newSig = targetMode.name + (primary?.key ?: "") + (primary?.signature() ?: "")
        val immediate = force || mode == Mode.HIDDEN || targetMode == Mode.PEEK || t != null
        if (!immediate) {
            val now = SystemClock.elapsedRealtime()
            if (newSig != pendingSig) {
                pendingSig = newSig; pendingSince = now
                h.removeCallbacks(settleRender)
                h.postDelayed(settleRender, SETTLE_MS)
                updater?.invoke()
                return
            }
            if (now - pendingSince < SETTLE_MS) { updater?.invoke(); return }
        }
        pendingSig = ""
        shown = primary
        shownKey = primary?.key
        switchTo(targetMode, primary)
    }

    private var pendingSig = ""
    private var lastSwitchKey: String? = null
    /** La isla abierta muestra todas las actividades como tarjetas apiladas. */
    private var stackMode = false
    /** La isla se acaba de descartar deslizándola a un lado. */
    private var swipedAway = false
    private var idleTouchCharging = false
    private var stackSig = ""
    private var stackFade: ValueAnimator? = null
    private var pendingSince = 0L
    private val settleRender = Runnable { render() }

    private fun Show.signature(): String = when {
        media != null -> "media:" + media.pkg   // al cambiar de canción se actualiza en su lugar, sin reconstruir
        item != null -> item.type.name + item.incoming   // el resto (tiempo, %, textos) se actualiza en su lugar
        else -> key
    }

    private var lastReconcile = 0L

    /** Borra de la isla lo que ya no existe en el sistema (p. ej. una grabación de pantalla que terminó). */
    private fun reconcile() {
        val keys = NotifListener.instance?.activeKeys() ?: return
        var changed = false
        // Linterna, grabación y carga no vienen de notificaciones: no se tocan
        val stale = IslandBus.ongoing.keys.filter { it !in keys && !it.startsWith("sys:") && it != "charge" }
        stale.forEach { IslandBus.ongoing.remove(it); changed = true }
        val staleRecent = IslandBus.recent.keys.filter { it !in keys && !it.startsWith("test") }
        staleRecent.forEach { IslandBus.recent.remove(it); changed = true }
        if (pinnedKey != null && (pinnedKey in stale || pinnedKey in staleRecent)) pinnedKey = null
        countdownTotals.keys.retainAll(IslandBus.ongoing.keys)
        if (changed) {
            if (shownKey in stale || shownKey in staleRecent) { mode = Mode.HIDDEN; shownKey = null }
            render(force = true)
        }
    }

    /** El analizador de audio solo trabaja mientras se ve la música sonando (y si está activado). */
    private fun updateAudioLevels() {
        AudioLevels.want(
            prefs.b(Prefs.F_REACTIVE, false) &&
                ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                shown?.media?.playing == true && (mode == Mode.COMPACT || mode == Mode.EXPANDED) && !hiddenNow()
        )
    }

    private fun tick() {
        if (!::root.isInitialized) return
        updateAudioLevels()
        val nowR = SystemClock.elapsedRealtime()
        if (nowR - lastReconcile > 10_000) { lastReconcile = nowR; reconcile() }
        updateTimerRing()
        // Al conectar o quitar el cargador, la isla en reposo acepta (o no) mantenerla presionada
        if (mode == Mode.IDLE && IslandBus.charging != idleTouchCharging) updateTouchWindow(Mode.IDLE, curW, curH)
        val now = SystemClock.elapsedRealtime()
        val tk = transientKey
        if (tk != null && now > transientDeadline && !(mode == Mode.EXPANDED && shownKey == tk)) {
            IslandBus.transient.removeAll { it.key == tk }
            transientKey = null
            render()
            return
        }
        if (mode == Mode.EXPANDED) {
            val typing = replyField?.text?.isNotEmpty() == true
            if (!typing && now - lastTouch > 12_000) { collapse(); return }
        }
        // Música pausada que caducó, bloqueo, etc.
        render()
    }

    // ------------------------------------------------------------ cambio de estado y animación

    private fun switchTo(newMode: Mode, s: Show?, slideDir: Int = 0) {
        val wide = newMode == Mode.PEEK || newMode == Mode.EXPANDED
        val w: Int
        val hh: Int
        var view: View? = null
        var upd: (() -> Unit)? = null
        replyField = null
        when (newMode) {
            Mode.IDLE, Mode.HIDDEN -> {
                w = idleW; hh = idleH
            }
            Mode.COMPACT -> {
                w = compactW; hh = compactH
                val r = buildCompact(s!!, hh); view = r.first; upd = r.second
            }
            Mode.PEEK -> {
                w = wideW; hh = dp(64) + cameraGap()
                view = buildPeek(s!!.item!!); upd = null
            }
            Mode.EXPANDED -> {
                w = wideW
                val stackPages = if (prefs.b(Prefs.F_STACK)) pages() else emptyList()
                stackMode = stackPages.size > 1 && stackPages.any { it.key == s!!.key }
                val r = if (stackMode) buildStack(s!!, stackPages, w) else buildExpanded(s!!, w)
                view = r.first; upd = r.second
                // Una sola tarjeta: se desliza a un lado para descartarla (con carrusel, el deslizamiento cambia de página)
                if (!stackMode && pages().size <= 1) {
                    val sh = s
                    view = SwipeDismissFrame(ctx).apply {
                        target = root
                        canDismiss = { canDismiss(sh) }
                        onTouched = { lastTouch = SystemClock.elapsedRealtime() }
                        onDismiss = { _ -> dismissAfterSwipe(sh) }
                        onSwipeUp = { if (sh?.item?.type == ItemType.NOTIFICATION) dismissCurrent() else collapse() }
                        // Tocar la tarjeta abre su app (como antes)
                        setOnClickListener { lastTouch = SystemClock.elapsedRealtime(); openCurrent(); collapse() }
                        addView(r.first)
                    }
                }
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                hh = min(view.measuredHeight + (if (!stackMode && pages().size > 1) dp(18) else 0), canvasH - dp(4))
            }
        }
        val prevMode = mode
        val sameCompact = newMode == Mode.COMPACT && prevMode == Mode.COMPACT && s?.key != null && s.key == lastSwitchKey
        lastSwitchKey = s?.key
        mode = newMode
        updater = upd

        // Contenido nuevo
        val dur = prefs.animMs.toLong()
        val emphasized = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        val opening = newMode == Mode.EXPANDED && prevMode != Mode.EXPANDED
        val closing = prevMode == Mode.EXPANDED && newMode != Mode.EXPANDED
        content?.let { old ->
            old.animate().cancel()
            when {
                slideDir != 0 -> old.animate().translationX(-slideDir * w * 0.6f).alpha(0f).setDuration(220)
                    .withEndAction { root.removeView(old) }.start()
                // Al abrir: la tarjeta tapa rápido los elementos de la isla
                opening -> old.animate().alpha(0f).setDuration((dur * 0.22f).toLong())
                    .withEndAction { root.removeView(old) }.start()
                // Al cerrar: primero se desvanece el contenido de la tarjeta
                closing -> old.animate().alpha(0f).setDuration((dur * 0.4f).toLong())
                    .withEndAction { root.removeView(old) }.start()
                else -> old.animate().alpha(0f).setDuration(140)
                    .withEndAction { root.removeView(old) }.start()
            }
        }
        content = view
        if (view != null) {
            root.addView(view, FrameLayout.LayoutParams(w, hh, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            when {
                slideDir != 0 -> {
                    view.alpha = 0f
                    view.translationX = slideDir * w * 0.6f
                    view.animate().translationX(0f).alpha(1f).setDuration(260)
                        .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
                }
                // Al abrir: el contenido aparece mientras la tarjeta crece de arriba hacia abajo
                opening -> {
                    view.alpha = 0f
                    view.translationY = -dpf(10f)
                    view.animate().alpha(1f).translationY(0f)
                        .setStartDelay((dur * 0.12f).toLong()).setDuration((dur * 0.7f).toLong())
                        .setInterpolator(emphasized).start()
                }
                // Mismo contenido que ya se veía: se reemplaza sin repetir la animación
                sameCompact -> view.alpha = 1f
                // Isla compacta: los elementos salen desde el centro (la cámara) hacia cada extremo,
                // creciendo, con un pequeño rebote
                newMode == Mode.COMPACT && view is ViewGroup && view.childCount >= 2 -> {
                    val delay = if (closing) dur else (dur * 0.35f).toLong()
                    val first = view.getChildAt(0)
                    val last = view.getChildAt(view.childCount - 1)
                    val dist = dpf(30f)
                    for (i in 0 until view.childCount) {
                        val c = view.getChildAt(i)
                        c.alpha = 0f; c.scaleX = 0.7f; c.scaleY = 0.7f
                    }
                    first.translationX = dist
                    last.translationX = -dist
                    // Frenado suave con un rebote muy leve que nunca pasa del borde de la isla
                    val soft = android.view.animation.PathInterpolator(0.25f, 0.9f, 0.35f, 1.02f)
                    for (i in 0 until view.childCount) {
                        val c = view.getChildAt(i)
                        c.animate().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f)
                            .setStartDelay(delay).setDuration(420)
                            .setInterpolator(soft).start()
                    }
                }
                else -> {
                    view.alpha = 0f
                    view.animate().alpha(1f)
                        .setStartDelay((dur * 0.3f).toLong()).setDuration(240)
                        .setInterpolator(emphasized).start()
                }
            }
        }
        dotsSig = "#reset"   // fuerza a quitar los puntos viejos aunque ya no haya carrusel
        refreshDots(newMode == Mode.EXPANDED)
        updateTimerRing()

        // Toques: la isla en reposo deja pasar los toques
        // El lienzo solo recibe toques cuando la isla está abierta (botones, barra, responder)
        var flags = baseFlags()
        flags = if (newMode == Mode.EXPANDED) flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            else flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val closingToIdle = newMode == Mode.IDLE && prevMode in setOf(Mode.COMPACT, Mode.PEEK, Mode.EXPANDED) && !shadeOpen && !swipedAway
        if (newMode == Mode.IDLE && prefs.b(Prefs.HIDE_IDLE, false) && !prefs.calibrate) {
            if (!closingToIdle) root.alpha = 0f   // si se está cerrando, se oculta al final de la animación
        } else if (swipedAway) {
            // Se fue deslizando: no se repite otra animación de cierre; lo siguiente aparece suave al terminar el cambio de tamaño
            root.animate().cancel()
            root.alpha = 0f
            root.animate().alpha(1f).setStartDelay(prefs.animMs.toLong()).setDuration(180).start()
        } else root.animate().alpha(1f).setStartDelay(0).setDuration(120).start()
        focusable = false
        lp.flags = flags
        safeUpdate()
        updateTouchWindow(newMode, even(w), hh)

        // Fondo: negro (o el color elegido); transparente en compacto si así se configuró.
        // Al abrir se vuelve sólido de inmediato; al cerrar, recién cuando termina de encogerse.
        val target = islandColor(newMode)
        h.removeCallbacks(applyBg)
        if (Color.alpha(target) == 0 && prevMode == Mode.EXPANDED) h.postDelayed(applyBg, prefs.animMs.toLong())
        else bg.setColor(target)

        animateTo(w, hh, radiusFor(w, hh, wide))
        // Vista de pila: la isla crece como siempre y luego su fondo se desvanece,
        // dejando cada tarjeta suelta con un espacio entre ellas
        stackFade?.cancel(); stackFade = null
        if (newMode == Mode.EXPANDED && stackMode) {
            stackFade = ValueAnimator.ofInt(255, 0).apply {
                startDelay = prefs.animMs.toLong(); duration = 220
                addUpdateListener { a -> bg.alpha = a.animatedValue as Int }
                start()
            }
        } else bg.alpha = 255

        // Ya no queda nada que mostrar (o se descartó): se encoge hacia la cámara y se desvanece,
        // como al cerrar una notificación; luego reaparece la píldora de reposo si está visible
        if (closingToIdle) {
            val showIdle = !(prefs.b(Prefs.HIDE_IDLE, false) && !prefs.calibrate)
            win.animate().cancel()
            win.pivotX = win.width / 2f
            win.pivotY = curH / 2f
            win.animate().alpha(0f).scaleX(0.55f).scaleY(0.4f).setDuration(240)
                .setInterpolator(android.view.animation.PathInterpolator(0.3f, 0f, 0.8f, 0.15f))
                .withEndAction {
                    win.scaleX = 1f; win.scaleY = 1f
                    if (showIdle && !shadeOpen) win.animate().alpha(1f).setDuration(180).start()
                    else if (!shadeOpen) { root.alpha = 0f; win.alpha = 1f }
                }.start()
        } else if (!shadeOpen && (win.alpha < 1f || win.scaleX != 1f)) {
            // Si algo nuevo llega a mitad de la animación de cierre, la isla vuelve completa
            win.animate().cancel()
            win.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).start()
        }
    }

    private fun even(v: Int) = max(2, v - (v and 1))

    /** Color de fondo de la isla según el modo (la tarjeta abierta siempre es sólida para leerse bien). */
    private fun islandColor(m: Mode): Int = when {
        prefs.b(Prefs.F_TRANSPARENT, false) && m != Mode.EXPANDED && m != Mode.PEEK -> Color.TRANSPARENT
        m == Mode.EXPANDED -> cardColor()
        else -> prefs.color
    }

    /** Fondo de la isla abierta: el color elegido, sólido. */
    private fun cardColor(): Int = prefs.color

    private val applyBg = Runnable { bg.setColor(islandColor(mode)) }

    private fun setIslandSize(w: Int, h: Int) {
        val p = root.layoutParams as FrameLayout.LayoutParams
        p.width = w; p.height = h
        root.layoutParams = p
    }

    /** La ventana táctil copia la forma final de la isla; invisible, así que no hay saltos. */
    private fun updateTouchWindow(m: Mode, w: Int, h: Int) {
        if (!::tlp.isInitialized) return
        val touchable = if (shadeOpen) false else when (m) {
            Mode.EXPANDED, Mode.HIDDEN -> false
            Mode.IDLE -> prefs.b(Prefs.F_TAP_SHADE) || IslandBus.charging
            else -> true
        }
        idleTouchCharging = m == Mode.IDLE && IslandBus.charging
        tlp.flags = if (touchable) baseFlags() else baseFlags() or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        tlp.width = max(1, w); tlp.height = max(1, h)
        tlp.x = lp.x; tlp.y = lp.y
        try { if (touch.isAttachedToWindow) wm.updateViewLayout(touch, tlp) } catch (_: Exception) { }
    }

    private fun animateTo(w0: Int, hh: Int, r: Float) {
        anim?.cancel()
        val w = even(w0)
        val sw = curW; val sh = curH; val sr = curR
        val bounce = prefs.bounce
        // El lienzo no cambia: solo la isla crece o se encoge por dentro, anclada arriba al centro
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = prefs.animMs.toLong()
            interpolator = if (bounce <= 0) android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                else OvershootInterpolator(bounce / 40f)
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                curW = even((sw + (w - sw) * f).toInt())
                curH = max(2, (sh + (hh - sh) * f).toInt())
                curR = max(0f, sr + (r - sr) * f)
                bg.cornerRadius = curR
                setIslandSize(curW, curH)
            }
            start()
        }
    }

    // ------------------------------------------------------------ carrusel de actividades

    private var dotsView: LinearLayout? = null
    private var dotsSig = ""

    /** Actividades entre las que se puede deslizar (música, cronómetro, Uber, llamada…). */
    private fun pages(): List<Show> {
        val list = candidates()
        val k = shownKey
        // Si se está viendo un aviso de paso, no forma parte del carrusel
        return if (k != null && list.none { it.key == k }) emptyList() else list
    }

    /** Puntos de página en la tarjeta abierta (en la isla compacta lo indica el contorno de la cámara). */
    private fun refreshDots(show: Boolean) {
        val p = if (show && mode == Mode.EXPANDED && !stackMode) pages() else emptyList()
        val sig = if (p.size > 1) p.joinToString { it.key } + "|" + shownKey else ""
        if (sig == dotsSig) return
        dotsSig = sig
        dotsView?.let { root.removeView(it) }
        dotsView = null
        if (p.size <= 1) return
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        p.forEach { pg ->
            val active = pg.key == shownKey
            val dot = View(ctx).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dpf(4f)
                    setColor(if (active) pal.islandText else Palette.blend(Color.BLACK, pal.islandText, 0.35f))
                }
                setOnClickListener {
                    val from = p.indexOfFirst { it.key == shownKey }
                    val to = p.indexOf(pg)
                    if (to != from) goToPage(pg, if (to > from) 1 else -1)
                }
            }
            box.addView(dot, LinearLayout.LayoutParams(if (active) dp(18) else dp(7), dp(7)).apply {
                leftMargin = dp(3); rightMargin = dp(3)
            })
        }
        root.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(24),
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(2) })
        dotsView = box
    }

    private fun changePage(dir: Int) {
        val p = pages()
        if (p.size < 2) return
        val i = p.indexOfFirst { it.key == shownKey }.coerceAtLeast(0)
        val j = (i + dir + p.size) % p.size
        goToPage(p[j], dir)
    }

    private fun goToPage(pg: Show, dir: Int) {
        lastTouch = SystemClock.elapsedRealtime()
        haptic()
        pinnedKey = pg.key       // al cerrar, la isla compacta muestra esta actividad
        shown = pg
        shownKey = pg.key
        dotsSig = "#reset"
        switchTo(if (mode == Mode.COMPACT) Mode.COMPACT else Mode.EXPANDED, pg, dir)
    }

    /** Tarjeta de carga (mantener presionada la isla en reposo mientras carga). */
    private fun openChargeCard() {
        lastTouch = SystemClock.elapsedRealtime()
        haptic()
        val it = IslandItem(key = "sys:charge", type = ItemType.CHARGING, pkg = "android", level = IslandBus.batteryLevel)
        val sh = Show(it.key, it.type, it, null)
        shown = sh; shownKey = sh.key
        IslandBus.transient.removeAll { t -> t.key == it.key }
        IslandBus.transient.addFirst(it)
        transientKey = it.key
        transientDeadline = SystemClock.elapsedRealtime() + 3000
        switchTo(Mode.EXPANDED, sh)
    }

    private fun expand() {
        val s = shown ?: return
        lastTouch = SystemClock.elapsedRealtime()
        haptic()
        switchTo(Mode.EXPANDED, s)
    }

    private fun collapse() {
        replyField?.let { hideKeyboard(it) }
        replyField = null
        val k = shownKey
        if (k != null && IslandBus.transient.any { it.key == k }) {
            IslandBus.transient.removeAll { it.key == k }
            transientKey = null
        }
        mode = Mode.HIDDEN // fuerza recalcular
        shownKey = null
        render(force = true)
    }

    private fun dismissCurrent() = dismissShow(shown)

    /** Lo mismo que en el panel: lo que está en curso (llamada, música sonando, temporizador,
     *  navegación, grabación, linterna, carga, descargas) no se quita deslizando. */
    private fun canDismiss(sh: Show?): Boolean {
        if (sh == null) return false
        sh.media?.let { m ->
            val st = m.controller.playbackState?.state
            return st != android.media.session.PlaybackState.STATE_PLAYING &&
                    st != android.media.session.PlaybackState.STATE_BUFFERING
        }
        val it = sh.item ?: return false
        if (IslandBus.transient.any { t -> t.key == it.key } && it.type != ItemType.CHARGING) return true
        return when (it.type) {
            ItemType.NOTIFICATION, ItemType.LOWBAT -> true
            ItemType.PROGRESS -> it.progressMax > 0 && it.progress >= it.progressMax
            else -> false
        }
    }

    /** Tras deslizar fuera la isla (compacta o una sola tarjeta): vuelve a su sitio y se descarta. */
    private fun dismissAfterSwipe(sh: Show?) {
        root.animate().cancel()
        root.translationX = 0f
        root.alpha = 0f
        swipedAway = true
        try { dismissShow(sh) } finally { swipedAway = false }
    }

    /** Descarta una tarjeta concreta (en la pila, la que se tocó; no la principal). */
    private fun dismissShow(sh: Show?) {
        val k = sh?.key ?: return
        // Si es una notificación normal, también se borra del panel del sistema
        val isNotif = sh.item?.type == ItemType.NOTIFICATION
        if (isNotif && !k.startsWith("test")) {
            try { NotifListener.instance?.cancelNotification(k) } catch (_: Exception) {}
        }
        if (IslandBus.recent.remove(k) == null) {
            if (IslandBus.transient.any { it.key == k }) {
                IslandBus.transient.removeAll { it.key == k }
                if (transientKey == k) transientKey = null
            } else {
                dismissed.add(k)
                h.postDelayed({ dismissed.remove(k) }, 10 * 60_000L)
            }
        }
        if (pinnedKey == k) pinnedKey = null
        haptic()
        // En la pila abierta: se quita solo esa tarjeta y las demás siguen a la vista
        if (mode == Mode.EXPANDED && stackMode) {
            lastTouch = SystemClock.elapsedRealtime()
            if (removeStackCard(k)) return
            // (no pages(): si la descartada era la principal, pages() quedaría vacía y se cerraría todo)
            val rest = candidates().filter { it.key != k }
            if (rest.isNotEmpty()) {
                val keep = rest.firstOrNull { it.key == shownKey && it.key != k } ?: rest.first()
                lastTouch = SystemClock.elapsedRealtime()
                shown = keep; shownKey = keep.key
                switchTo(Mode.EXPANDED, keep)
                return
            }
        }
        if (shownKey == k) shownKey = null
        render(force = true)
    }

    // ------------------------------------------------------------ gestos

    private fun setupGestures() {
        val gd = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                lastTouch = SystemClock.elapsedRealtime()
                when (mode) {
                    Mode.COMPACT, Mode.PEEK -> expand()
                    Mode.IDLE -> if (prefs.b(Prefs.F_TAP_SHADE)) openShade()
                    Mode.EXPANDED -> { openCurrent(); collapse() }
                    else -> {}
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (mode == Mode.COMPACT || mode == Mode.PEEK || mode == Mode.EXPANDED) {
                    haptic(); openCurrent(); collapse()
                } else if (mode == Mode.IDLE && IslandBus.charging) openChargeCard()
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                lastTouch = SystemClock.elapsedRealtime()
                if (abs(vy) > abs(vx)) {
                    if (vy < -600) {
                        if (mode == Mode.EXPANDED && (stackMode || shown?.item?.type != ItemType.NOTIFICATION)) collapse() else dismissCurrent()
                        return true
                    }
                    if (vy > 600 && (mode == Mode.COMPACT || mode == Mode.PEEK)) { expand(); return true }
                    if (vy > 300 && mode == Mode.IDLE) { openShade(); return true }
                } else if (mode == Mode.EXPANDED && abs(vx) > 500 && pages().size > 1) {
                    changePage(if (vx < 0) 1 else -1)
                    return true
                } else if (mode == Mode.COMPACT && abs(vx) > 500 && pages().size > 1) {
                    changePage(if (vx < 0) 1 else -1)
                    return true
                } else if (mode == Mode.COMPACT && shown?.media != null && abs(vx) > 600) {
                    val tc = shown!!.media!!.controller.transportControls
                    if (vx < 0) tc.skipToNext() else tc.skipToPrevious()
                    haptic()
                    return true
                }
                return false
            }
        })
        // Lienzo abierto: tocar fuera de la tarjeta la cierra
        win.setOnTouchListener { _, ev ->
            if (mode == Mode.EXPANDED && (ev.actionMasked == MotionEvent.ACTION_OUTSIDE || ev.actionMasked == MotionEvent.ACTION_DOWN)) {
                collapse(); true
            } else false
        }
        // Isla compacta / reposo: los gestos llegan por la ventana táctil
        // Isla compacta: deslizarla a un lado la descarta, como una notificación (si se puede)
        val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
        var dX = 0f; var dY = 0f; var dragging = false
        var vt: android.view.VelocityTracker? = null
        touch.setOnTouchListener { _, ev ->
            lastTouch = SystemClock.elapsedRealtime()
            val compact = mode == Mode.COMPACT || mode == Mode.PEEK
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dX = ev.rawX; dY = ev.rawY; dragging = false
                    vt?.recycle(); vt = android.view.VelocityTracker.obtain(); vt?.addMovement(ev)
                }
                MotionEvent.ACTION_MOVE -> {
                    vt?.addMovement(ev)
                    val dx = ev.rawX - dX; val dy = ev.rawY - dY
                    if (!dragging && compact && canDismiss(shown) && abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.6f) {
                        dragging = true
                        root.animate().cancel()
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        gd.onTouchEvent(cancel); cancel.recycle()
                    }
                    if (dragging) {
                        root.translationX = dx
                        root.alpha = (1f - abs(dx) / (curW * 1.3f)).coerceIn(0.15f, 1f)
                        return@setOnTouchListener true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                    dragging = false
                    vt?.addMovement(ev); vt?.computeCurrentVelocity(1000)
                    val vx = vt?.xVelocity ?: 0f
                    vt?.recycle(); vt = null
                    val dx = ev.rawX - dX
                    val fling = abs(vx) > 1200 && Math.signum(vx) == Math.signum(dx)
                    if (ev.actionMasked == MotionEvent.ACTION_UP && (abs(dx) > curW * 0.45f || fling)) {
                        val sh = shown
                        haptic()
                        root.animate().translationX(Math.signum(dx) * (curW + dp(40))).alpha(0f).setDuration(160)
                            .withEndAction { dismissAfterSwipe(sh) }.start()
                    } else {
                        root.animate().translationX(0f).alpha(1f).setDuration(220)
                            .setInterpolator(OvershootInterpolator(1.2f)).start()
                    }
                    return@setOnTouchListener true
                }
            }
            gd.onTouchEvent(ev)
        }
        // Isla abierta: gestos sobre la tarjeta (deslizar entre páginas, cerrar)
        root.setOnTouchListener { _, ev ->
            lastTouch = SystemClock.elapsedRealtime()
            gd.onTouchEvent(ev)
        }
    }

    // ------------------------------------------------------------ acciones

    private fun sendPI(pi: PendingIntent?, fill: Intent? = null): Boolean {
        if (pi == null) return false
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                )
                pi.send(ctx, 0, fill, null, null, null, o.toBundle())
            } else pi.send(ctx, 0, fill)
            true
        } catch (_: Exception) { false }
    }

    private fun openCurrent() {
        val s = shown ?: return
        if (s.media != null) {
            val pi = s.media.controller.sessionActivity
            if (!sendPI(pi)) launchApp(s.media.pkg)
            return
        }
        val it = s.item ?: return
        IslandBus.recent.remove(it.key)
        if (pinnedKey == it.key) pinnedKey = null
        if (it.pkg == ctx.packageName) return
        if (!sendPI(it.contentIntent)) launchApp(it.pkg)
    }

    private fun launchApp(pkg: String) {
        try {
            val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        } catch (_: Exception) { }
    }

    private fun sendReply(action: Notification.Action, text: String) {
        val inputs = action.remoteInputs ?: return
        val intent = Intent()
        val b = Bundle()
        for (ri in inputs) b.putCharSequence(ri.resultKey, text)
        RemoteInput.addResultsToIntent(inputs, intent, b)
        sendPI(action.actionIntent, intent)
        shownKey?.let { k -> IslandBus.recent.remove(k); if (pinnedKey == k) pinnedKey = null }
    }

    private fun setFocusable(on: Boolean) {
        if (focusable == on) return
        focusable = on
        lp.flags = if (on) lp.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        else lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        safeUpdate()
    }

    private fun hideKeyboard(v: View) {
        try { ctx.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken, 0) } catch (_: Exception) { }
        setFocusable(false)
    }

    // ------------------------------------------------------------ piezas de interfaz

    private fun tv(text: CharSequence, sp: Float, color: Int, bold: Boolean = false, lines: Int = 1): TextView =
        TextView(ctx).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            setTextColor(color)
            typeface = Palette.font(medium = bold)
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

    /** "Sonando", ignorando pausas de una fracción de segundo (transmisiones en vivo que cargan). */
    private fun steadyPlaying(m: MediaInfo): Boolean {
        val now = SystemClock.elapsedRealtime()
        // Los navegadores a veces siguen diciendo "reproduciendo" sin que suene nada:
        // se confirma con Android que de verdad sale audio
        if (SiteIcons.isBrowser(m.pkg)) {
            if (audioManager.isMusicActive) lastAudioAt = now
            else if (now - lastAudioAt > 2500) return false
        }
        return m.playing || now - lastPlayingAt < 2000
    }

    private val audioManager by lazy { ctx.getSystemService(android.media.AudioManager::class.java) }
    private var lastAudioAt = 0L

    /** Ícono del sitio si la música viene de un navegador (YouTube, SoundCloud…); si no, null. */
    private fun siteIcon(m: MediaInfo): Drawable? =
        m.origin?.let { SiteIcons.get(ctx, it) { IslandBus.changed() } }

    private fun appIcon(pkg: String): Drawable? = try { ctx.packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }

    private fun img(d: Drawable?, size: Int, radius: Float = size / 2f): ImageView = ImageView(ctx).apply {
        setImageDrawable(d ?: ColorDrawable(0xFF333333.toInt()))
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams = LinearLayout.LayoutParams(size, size)
        roundCorners(radius)
    }

    private fun chrono(item: IslandItem, sp: Float, color: Int): Chronometer = Chronometer(ctx).apply {
        base = SystemClock.elapsedRealtime() + (item.chronoWhen - System.currentTimeMillis())
        if (Build.VERSION.SDK_INT >= 24) isCountDown = item.countDown
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = Palette.font(medium = true, display = true)
        includeFontPadding = false
        start()
    }

    private fun row(): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun col(): LinearLayout = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private fun spacer(): View = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }

    private fun weighted(v: View, lm: Int = 0): View {
        v.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = lm }
        return v
    }

    /** Copia el código de verificación al portapapeles y avisa. */
    private fun copyCode(code: String) {
        try {
            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("código", code))
            haptic()
            // En Android 13+ el sistema ya muestra su propio aviso de copiado; en versiones previas lo mostramos
            if (Build.VERSION.SDK_INT < 33) android.widget.Toast.makeText(ctx, "Código copiado", android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {}
    }

    private fun pill(text: String, color: Int, textColor: Int = pal.islandOnTonal, onClick: () -> Unit): TextView =
        tv(text, 14f, textColor, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply { setColor(color); cornerRadius = dpf(22f) }
            setOnClickListener { onClick() }
        }

    private val pal get() = Palette(ctx, prefs.b(Prefs.F_MY))

    private fun baseAccent(): Int =
        if (prefs.b(Prefs.F_MY) && Build.VERSION.SDK_INT >= 31) pal.islandAccent else prefs.accent

    /** Color de texto/ícono legible sobre el acento. */
    private fun onAccentFor(c: Int): Int {
        val p = pal
        if (prefs.b(Prefs.F_MY) && Build.VERSION.SDK_INT >= 31 && c == p.islandAccent) return p.islandOnAccent
        val lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255
        return if (lum > 0.6) Palette.blend(c, Color.BLACK, 0.8f) else Color.WHITE
    }

    private val countdownTotals = HashMap<String, Long>()

    /** Duración total de un temporizador (la mayor que se ha visto; sobrevive a las pausas). */
    private fun timerTotal(key: String, remaining: Long): Long {
        val prev = countdownTotals[key]
        val t = if (prev == null || remaining > prev * 1.05f) max(remaining, 1000L) else prev
        countdownTotals[key] = t
        return t
    }

    /** Lo que falta de un temporizador (1 → 0), corriendo o en pausa; null si no es temporizador. */
    private fun timerFraction(c: IslandItem): Float? {
        if (c.type != ItemType.TIMER || !c.countDown) return null
        val remaining = if (c.pausedMs >= 0) c.pausedMs else if (c.showChrono) c.chronoWhen - System.currentTimeMillis() else return null
        return (remaining.toFloat() / timerTotal(c.key, remaining)).coerceIn(0f, 1f)
    }

    /** Cuánto falta del temporizador (1 → 0) o el avance de una actividad en vivo; -1 si no aplica. */
    private fun ringFraction(it: IslandItem): Float {
        if (prefs.b(Prefs.F_TIMER_RING)) return -1f   // el progreso ya se ve en el contorno de la cámara
        if (it.showChrono && it.countDown) {
            val remaining = it.chronoWhen - System.currentTimeMillis()
            val total = timerTotal(it.key, remaining)
            return (remaining.toFloat() / total).coerceIn(0f, 1f)
        }
        if (it.progressMax > 0 && it.progress > 0) return it.progress.toFloat() / it.progressMax
        if (it.progressMax > 0 || it.progress < 0 && it.type == ItemType.LIVE && it.badge.isEmpty() && !it.showChrono) return -2f
        return -1f
    }

    /** La misma vista que dibuja el sistema para esta notificación (en modo oscuro, con sus botones reales). */
    private fun systemView(n: Notification, pkg: String, parent: ViewGroup): View? {
        val conf = Configuration(ctx.resources.configuration)
        conf.uiMode = (conf.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        val night = ctx.createConfigurationContext(conf)
        @Suppress("DEPRECATION")
        var rv = n.bigContentView ?: n.contentView
        if (rv == null) {
            rv = try {
                val pc = ctx.createPackageContext(pkg, android.content.Context.CONTEXT_RESTRICTED).createConfigurationContext(conf)
                val b = Notification.Builder.recoverBuilder(pc, n)
                b.createBigContentView() ?: b.createContentView()
            } catch (_: Exception) { null }
        }
        if (rv == null) return null
        return try { rv.apply(night, parent) } catch (_: Exception) { null }
    }

    /** Dato corto e informativo cuando no hay cronómetro: tiempo, distancia, estado ("Pausado"), etc. */
    private data class ChargeStats(val level: Int, val volts: Double, val watts: Double, val tempC: Double, val minutesLeft: Int)

    private fun chargeStats(): ChargeStats {
        val i = try { ctx.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)) } catch (_: Exception) { null }
        val l = i?.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val sc = i?.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100) ?: 100
        val level = if (l >= 0 && sc > 0) l * 100 / sc else IslandBus.batteryLevel
        val mv = i?.getIntExtra(android.os.BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val volts = if (mv > 1000) mv / 1000.0 else mv.toDouble()
        val tempC = (i?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val bm = ctx.getSystemService(android.os.BatteryManager::class.java)
        val cur = try { bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0 } catch (_: Exception) { 0 }
        // Microamperios en la mayoría; algunos teléfonos lo dan en miliamperios
        val amps = if (cur == Int.MIN_VALUE) 0.0 else if (abs(cur) > 20_000) abs(cur) / 1_000_000.0 else abs(cur) / 1000.0
        val left = try { if (Build.VERSION.SDK_INT >= 28) bm?.computeChargeTimeRemaining() ?: -1L else -1L } catch (_: Exception) { -1L }
        return ChargeStats(level, volts, amps * volts, tempC, if (left > 0) ((left + 59_999) / 60_000).toInt() else -1)
    }

    private fun fmtMinutes(m: Int): String = if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"

    /** Distancia a la próxima maniobra ("350 m") a partir del texto de la navegación. */
    private fun navDistance(it: IslandItem): String {
        val m = Regex("""(\d+(?:[.,]\d+)?)\s?(km|m|mi|ft|yd|pies)\b""", RegexOption.IGNORE_CASE).find(it.title + " " + it.text)
        if (m != null) return m.value
        if (it.badge.isNotEmpty()) return it.badge
        return it.title.take(8)
    }

    /** Instrucción sin la distancia ("En la rotonda, toma la 2.ª salida"). */
    private fun navInstruction(it: IslandItem): String {
        val d = navDistance(it)
        val t = it.title.replace(d, "").trim(' ', '·', '-', ',', '–')
        return when {
            t.isNotEmpty() && it.text.isNotEmpty() && t.length < 4 -> it.text
            t.isNotEmpty() -> t
            else -> it.text
        }
    }

    private fun shortInfo(it: IslandItem): String {
        val sources = listOf(it.text, it.title).filter { s -> s.isNotBlank() }
        // 1) Algo con números: "4:32", "5 min", "1,2 km", "3 paradas"
        val num = Regex("""\d{1,2}:\d{2}(:\d{2})?|\d+([.,]\d+)?\s?(min|h|km|m|s|%)\b|\d+([.,]\d+)?""", RegexOption.IGNORE_CASE)
        for (src in sources) num.find(src)?.let { m -> return m.value.trim().take(9) }
        // 2) Una palabra corta que describa el estado
        for (src in sources) {
            val word = src.trim().split(Regex("\\s+")).firstOrNull { w -> w.length in 3..9 }
            if (word != null) return word.trimEnd('.', ',', ':')
        }
        return if (it.type == ItemType.TIMER) "Reloj" else it.appName.take(9)
    }

    private fun luminance(c: Int): Double =
        (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255

    /** Dato corto a la derecha de la isla: cronómetro, texto en vivo o porcentaje. */
    private fun liveValue(it: IslandItem, color: Int, sp: Float): View = when {
        it.showChrono -> chrono(it, sp, color)
        it.badge.isNotEmpty() -> tv(it.badge.take(9), sp, color, bold = true)
        it.progressMax > 0 && it.progress > 0 -> tv("${it.progress * 100 / it.progressMax}%", sp, color, bold = true)
        else -> tv(shortInfo(it), sp, color, bold = true)
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun accentFor(s: Show): Int = when (s.type) {
        ItemType.CALL -> GREEN
        ItemType.TIMER -> ORANGE
        ItemType.LIVE -> s.item?.color?.takeIf { it != 0 && Color.alpha(it) > 0 && luminance(it) > 0.25 } ?: baseAccent()
        ItemType.CHARGING -> GREEN
        ItemType.LOWBAT -> RED
        ItemType.RECORDING -> RED
        ItemType.TORCH -> pal.islandText
        ItemType.NAV -> BLUE
        ItemType.MEDIA -> if (prefs.b(Prefs.F_ART_COLOR, false) && s.media?.art != null) s.media.art.vividColor() else baseAccent()
        else -> baseAccent()
    }

    // ---- Compacta: icono a la izquierda, dato a la derecha

    private fun buildCompact(s: Show, hh: Int): Pair<View, (() -> Unit)?> {
        val r = row()
        // Márgenes proporcionales a la altura: los elementos "respiran" dentro de la píldora
        val vpad = max(dp(5), (hh * 0.16f).toInt())
        val hpad = max(dp(6), (hh * 0.2f).toInt())
        val inner = hh - vpad * 2
        r.setPadding(hpad, vpad, hpad, vpad)
        val accent = accentFor(s)
        var upd: (() -> Unit)? = null
        when (s.type) {
            ItemType.MEDIA -> {
                val m = s.media!!
                // Navegador: la miniatura si el sitio la manda (videos de YouTube); si no, el ícono de la pestaña.
                // Con la opción "siempre el ícono", nunca la miniatura. En apps normales, la portada.
                val fromBrowser = SiteIcons.isBrowser(m.pkg) && (m.art == null || prefs.b(Prefs.F_TAB_ICON, false))
                val art = img(if (fromBrowser) (siteIcon(m) ?: appIcon(m.pkg))
                    else (m.art?.let { android.graphics.drawable.BitmapDrawable(ctx.resources, it) } ?: appIcon(m.pkg)), inner, inner / 2f * 0.6f)
                var shownOrigin = if (fromBrowser && siteIcon(m) != null) m.origin else null
                val wave = WaveView(ctx).apply { color = accent; playing = steadyPlaying(m) }
                r.addView(art); r.addView(spacer())
                val waveSlot = FrameLayout(ctx)
                waveSlot.addView(wave, FrameLayout.LayoutParams((inner * 0.78f).toInt(), (inner * 0.62f).toInt(), Gravity.CENTER))
                r.addView(waveSlot, LinearLayout.LayoutParams(inner, inner))
                var artId = m.art?.fingerprint() ?: -1L
                upd = {
                    shown?.media?.let { mm ->
                        // Las transmisiones en vivo reportan pausas de una fracción de segundo: se ignoran
                        wave.playing = steadyPlaying(mm)
                        // Nueva portada: fundido suave; si aún no llega, se mantiene la anterior
                        val bmp = mm.art
                        // Navegador: el ícono del sitio en cuanto esté listo (y se queda)
                        // (si cambia de pestaña, por ejemplo de una radio a YouTube, cambia el ícono)
                        val iconMode = SiteIcons.isBrowser(mm.pkg) && (bmp == null || prefs.b(Prefs.F_TAB_ICON, false))
                        if (iconMode && mm.origin != null && mm.origin != shownOrigin) siteIcon(mm)?.let { art.setImageDrawable(it); shownOrigin = mm.origin; artId = -1L }
                        if (!iconMode && bmp != null && bmp.fingerprint() != artId) {
                            shownOrigin = null
                            artId = bmp.fingerprint()
                            art.animate().alpha(0.25f).setDuration(120).withEndAction {
                                art.setImageBitmap(bmp)
                                art.animate().alpha(1f).setDuration(220).start()
                            }.start()
                            if (prefs.b(Prefs.F_ART_COLOR, false)) wave.color = bmp.vividColor()
                        }
                    }
                }
            }
            ItemType.CALL -> {
                val it = s.item!!
                val ic = ImageView(ctx).apply { setImageResource(android.R.drawable.sym_action_call); setColorFilter(GREEN) }
                r.addView(ic, LinearLayout.LayoutParams(inner, inner))
                r.addView(spacer())
                if (it.showChrono) r.addView(chrono(it, 13f, GREEN))
                else {
                    // Punto verde que late (sin texto, para no quedar detrás de la cámara)
                    val dot = View(ctx).apply {
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(GREEN) }
                    }
                    r.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(4) })
                    ValueAnimator.ofFloat(1f, 0.3f).apply {
                        duration = 650; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
                        addUpdateListener { a -> dot.alpha = a.animatedValue as Float; if (!dot.isAttachedToWindow && a.currentPlayTime > 2000) a.cancel() }
                        start()
                    }
                }
            }
            ItemType.TIMER, ItemType.LIVE -> {
                val it = s.item!!
                val col = if (s.type == ItemType.TIMER) ORANGE else accent
                val ri = ProgressRingIcon(ctx).apply {
                    color = col
                    icon.setImageDrawable(if (s.type == ItemType.LIVE) (it.largeIcon ?: it.icon) else it.icon)
                }
                r.addView(ri, LinearLayout.LayoutParams(inner + dp(2), inner + dp(2)))
                r.addView(spacer())
                // El dato de la derecha se reemplaza en silencio cuando cambia (sin reconstruir la isla)
                val valueBox = FrameLayout(ctx)
                r.addView(valueBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                var valueSig = ""
                upd = {
                    val cur = IslandBus.ongoing[s.key] ?: it
                    ri.fraction = ringFraction(cur)
                    val pct = if (cur.progressMax > 0) cur.progress * 100 / cur.progressMax else -1
                    val vs = "" + cur.showChrono + cur.chronoWhen + cur.countDown + cur.badge + pct + cur.pausedMs
                    if (vs != valueSig) {
                        valueSig = vs
                        valueBox.removeAllViews()
                        valueBox.addView(liveValue(cur, col, 13f))
                    }
                }
                upd()
            }
            ItemType.PROGRESS -> {
                r.addView(img(s.item!!.icon, inner))
                r.addView(spacer())
                val t = tv("", 13f, accent, bold = true)
                r.addView(t)
                upd = {
                    val c = IslandBus.ongoing[s.key] ?: s.item
                    t.text = if (c.progress < 0 || c.progressMax <= 0) "···" else "${c.progress * 100 / c.progressMax}%"
                }
                upd()
            }
            ItemType.TORCH -> {
                val g = TorchGlyph(ctx).apply { color = pal.islandText }
                r.addView(g, LinearLayout.LayoutParams(inner, inner))
                r.addView(spacer())
                val pct = tv("${s.item!!.level}%", 13f, pal.islandText, bold = true)
                r.addView(pct)
                upd = { (IslandBus.ongoing[s.key] ?: shown?.item)?.let { pct.text = "${it.level}%" } }
            }
            ItemType.RECORDING -> {
                r.addView(RecBarsView(ctx).apply { color = RED }, LinearLayout.LayoutParams((inner * 1.1f).toInt(), (inner * 0.8f).toInt()))
                r.addView(spacer())
                r.addView(chrono(s.item!!, 13f, pal.islandText))
            }
            ItemType.NAV -> {
                val it = s.item!!
                val ic = img(it.largeIcon ?: it.icon, inner, inner * 0.22f)
                if (it.largeIcon != null) ic.scaleType = ImageView.ScaleType.FIT_CENTER
                r.addView(ic)
                r.addView(spacer())
                val dist = tv(navDistance(it), 13f, pal.islandText, bold = true)
                r.addView(dist)
                upd = {
                    (IslandBus.ongoing[s.key])?.let { cur ->
                        dist.text = navDistance(cur)
                        if (cur.largeIcon != null) ic.setImageDrawable(cur.largeIcon)
                    }
                }
            }
            ItemType.CHARGING, ItemType.LOWBAT -> {
                // Solo en los extremos: el centro queda libre para la cámara
                val it = s.item!!
                val bat = BatteryGlyph(ctx).apply {
                    color = accent; charging = s.type == ItemType.CHARGING; level = 0
                }
                r.addView(bat, LinearLayout.LayoutParams((inner * 1.25f).toInt(), inner))
                bat.post { bat.level = it.level }
                r.addView(spacer())
                val pctView = tv("${it.level}%", 13f, accent, bold = true)
                r.addView(pctView)
                if (s.type == ItemType.CHARGING) upd = {
                    val lv = IslandBus.batteryLevel
                    if (lv > 0 && pctView.text != "$lv%") { pctView.text = "$lv%"; bat.level = lv }
                }
            }
            ItemType.NOTIFICATION -> {
                // Izquierda: foto del contacto o ícono de la app. Derecha: cuántas notificaciones tiene esa app.
                val it = s.item!!
                r.addView(img(it.largeIcon ?: it.icon, inner))
                r.addView(spacer())
                if (it.otpCode.isNotEmpty()) {
                    // Código detectado: se muestra el número y un botón para copiarlo
                    val otp = it.otpCode
                    r.addView(tv(otp, 15f, pal.islandText, bold = true))
                    r.addView(View(ctx), LinearLayout.LayoutParams(dp(8), 1))
                    r.addView(CopyGlyph(ctx).apply {
                        color = onAccentFor(baseAccent()); bg = baseAccent()
                        setOnClickListener { lastTouch = SystemClock.elapsedRealtime(); copyCode(otp) }
                    }, LinearLayout.LayoutParams(inner, inner))
                    return Pair(r, null)
                }
                val appColor = ringColorFor(it.pkg)
                val badgeH = (inner * 0.72f).toInt()
                val badge = tv("1", 12f, onAccentFor(appColor), bold = true).apply {
                    gravity = Gravity.CENTER
                    minWidth = badgeH
                    setPadding(dp(5), 0, dp(5), 0)
                    background = GradientDrawable().apply { setColor(appColor); cornerRadius = badgeH / 2f }
                }
                // Centrado en un espacio del mismo ancho que el ícono del otro lado: queda a la misma
                // distancia de la cámara (si el número crece, crece hacia ambos lados)
                val slot = FrameLayout(ctx)
                slot.addView(badge, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, badgeH, Gravity.CENTER))
                r.addView(slot, LinearLayout.LayoutParams(inner, inner))
                upd = {
                    val n = max(1, NotifListener.instance?.countFor(it.pkg) ?: 1)
                    badge.text = if (n > 99) "99+" else n.toString()
                }
                upd()
            }
        }
        return Pair(r, upd)
    }

    // ---- Vistazo: notificación entrante

    private fun buildPeek(it: IslandItem): View {
        val r = row()
        r.setPadding(dp(12), cameraGap(), dp(16), dp(10))
        r.addView(img(it.largeIcon ?: it.icon, dp(46)))
        val c = col()
        c.addView(tv(it.title.ifEmpty { it.appName }, 15f, pal.islandText, bold = true))
        c.addView(tv(it.text, 13.5f, pal.islandSubtext, lines = 1).apply { setPadding(0, dp(3), 0, 0) })
        r.addView(weighted(c, dp(12)))
        if (it.otpCode.isNotEmpty()) {
            // Código recién llegado: botón para copiarlo sin abrir nada
            val otp = it.otpCode
            r.addView(CopyGlyph(ctx).apply {
                color = onAccentFor(baseAccent()); bg = baseAccent()
                setOnClickListener { lastTouch = SystemClock.elapsedRealtime(); copyCode(otp) }
            }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { leftMargin = dp(8) })
        } else if (it.largeIcon != null && it.icon != null) {
            r.addView(img(it.icon, dp(20), dpf(5f)).apply {
                (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(8)
            })
        }
        return r
    }

    // ---- Expandida

    // ---- Reproductor igual al del sistema (portada de fondo, píldora de play, barra ondulada)

    private fun buildMediaPlayer(s: Show, w: Int): Pair<View, (() -> Unit)?> {
        val m0 = s.media!!
        val H = dp(176)
        val frame = FrameLayout(ctx)
        val bgImg = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val scrim = View(ctx).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xA6000000.toInt(), 0x8C000000.toInt(), 0x80000000.toInt()))
        }
        frame.addView(bgImg, FrameLayout.LayoutParams(w, H))
        frame.addView(scrim, FrameLayout.LayoutParams(w, H))

        val c = col()
        c.setPadding(dp(16), dp(12), dp(16), dp(8))
        frame.addView(c, FrameLayout.LayoutParams(w, H))

        // Fila superior: ícono de la app y píldora de salida de audio (el centro queda para la cámara)
        val top = row()
        val appCircle = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(4), dp(4), dp(4), dp(4)) }
        val appBg = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        appCircle.background = appBg
        top.addView(appCircle, LinearLayout.LayoutParams(dp(24), dp(24)))
        top.addView(spacer())
        val chipBg = GradientDrawable().apply { cornerRadius = dpf(12f) }
        val chip = row().apply {
            background = chipBg
            setPadding(dp(9), 0, dp(11), 0)
            setOnClickListener { lastTouch = SystemClock.elapsedRealtime(); haptic(); openOutputSwitcher() }
        }
        val chipIcon = GlyphView(ctx, GlyphView.Kind.PHONE)
        val chipText = tv("", 13f, Color.BLACK, bold = true).apply { setPadding(dp(5), 0, 0, 0) }
        chip.addView(chipIcon, LinearLayout.LayoutParams(dp(18), dp(18)))
        chip.addView(chipText)
        top.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(24)))
        c.addView(top)
        c.addView(View(ctx), LinearLayout.LayoutParams(1, 0, 1f))

        // Título, artista (con la "E" de explícito) y botón de play
        val mid = row()
        val txt = col()
        val title = tv("", 17f, Color.WHITE, bold = true).apply { typeface = Palette.font(medium = true, display = true) }
        val artistRow = row().apply { setPadding(0, dp(2), 0, 0) }
        val eBadge = tv("E", 9f, 0xDDFFFFFF.toInt(), bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { setStroke(dp(1), 0xDDFFFFFF.toInt()); cornerRadius = dpf(2f) }
            layoutParams = LinearLayout.LayoutParams(dp(13), dp(13)).apply { rightMargin = dp(8) }
        }
        val artist = tv("", 15f, 0xF2FFFFFF.toInt()).apply { typeface = Palette.font(display = true) }
        artistRow.addView(eBadge); artistRow.addView(artist)
        txt.addView(title); txt.addView(artistRow)
        mid.addView(weighted(txt))
        val playBg = GradientDrawable().apply { cornerRadius = dpf(if (m0.playing) 16f else 24f) }
        val play = GlyphView(ctx, if (m0.playing) GlyphView.Kind.PAUSE else GlyphView.Kind.PLAY).apply {
            background = playBg
            setPadding(dp(13), dp(13), dp(13), dp(13))
            setOnClickListener {
                lastTouch = SystemClock.elapsedRealtime(); haptic()
                val mm = shown?.media ?: return@setOnClickListener
                if (mm.playing) mm.controller.transportControls.pause() else mm.controller.transportControls.play()
            }
        }
        mid.addView(play, LinearLayout.LayoutParams(dp(72), dp(48)).apply { leftMargin = dp(10) })
        c.addView(mid)

        // Fila inferior: anterior, onda, siguiente y botones propios de la app
        val bottom = row()
        bottom.setPadding(0, dp(10), 0, 0)
        fun glyphBtn(k: GlyphView.Kind, onClick: () -> Unit) = GlyphView(ctx, k).apply {
            color = Color.WHITE
            setPadding(dp(9), dp(9), dp(9), dp(9))
            setOnClickListener { lastTouch = SystemClock.elapsedRealtime(); haptic(); onClick() }
        }
        bottom.addView(glyphBtn(GlyphView.Kind.PREV) { shown?.media?.controller?.transportControls?.skipToPrevious() },
            LinearLayout.LayoutParams(dp(36), dp(36)))
        val seek = SquigglyProgress(ctx).apply {
            strokeDp = 2.6f; amplitudeDp = 2.4f; wavelengthDp = 26f; thumbW = 3.2f; thumbH = 17f; restAlpha = 95
            color = Color.WHITE; playing = steadyPlaying(m0)
        }
        var dragging = false
        seek.onDrag = { d -> dragging = d; lastTouch = SystemClock.elapsedRealtime() }
        seek.onSeek = { f -> shown?.media?.let { mm -> if (mm.duration > 0) mm.controller.transportControls.seekTo((mm.duration * f).toLong()) } }
        bottom.addView(seek, LinearLayout.LayoutParams(0, dp(28), 1f).apply { leftMargin = dp(8); rightMargin = dp(8) })
        bottom.addView(glyphBtn(GlyphView.Kind.NEXT) { shown?.media?.controller?.transportControls?.skipToNext() },
            LinearLayout.LayoutParams(dp(36), dp(36)))
        val customBox = row()
        bottom.addView(customBox)
        c.addView(bottom)

        var lastSig = ""
        var lastCustom = ""
        var lastOut = ""
        var wasPlaying = m0.playing
        var tone: Int
        val upd: () -> Unit = upd@{
            val mm = shown?.media ?: return@upd
            val site = siteIcon(mm)
            val sig = mm.pkg + mm.title + mm.artist + (mm.art?.fingerprint() ?: 0) + (site != null) + mm.origin
            if (sig != lastSig) {
                lastSig = sig
                title.text = mm.title
                artist.text = mm.artist
                eBadge.visibility = if (mm.explicit) View.VISIBLE else View.GONE
                if (mm.art != null) bgImg.setImageBitmap(mm.art) else bgImg.setImageDrawable(ColorDrawable(pal.islandTonal))
                tone = mm.art?.pastel()
                    ?: if (Build.VERSION.SDK_INT >= 31 && prefs.b(Prefs.F_MY)) pal.a1_100 else baseAccent()
                val onTone = Palette.blend(tone, Color.BLACK, 0.88f)
                playBg.setColor(tone); play.color = onTone
                appBg.setColor(tone)
                chipBg.setColor(tone); chipIcon.color = onTone; chipText.setTextColor(onTone)
                val small = IslandBus.mediaIcons[mm.pkg]
                if (site != null) {
                    // Música del navegador: el ícono de la pestaña (YouTube, SoundCloud…) en lugar del navegador
                    appCircle.setImageDrawable(site); appCircle.clearColorFilter(); appCircle.setPadding(0, 0, 0, 0); appCircle.roundCorners(dpf(12f))
                } else if (small != null) { appCircle.setImageDrawable(small.constantState?.newDrawable()?.mutate() ?: small); appCircle.setColorFilter(onTone) }
                else { appCircle.setImageDrawable(appIcon(mm.pkg)); appCircle.clearColorFilter(); appCircle.setPadding(0, 0, 0, 0); appCircle.roundCorners(dpf(12f)) }
                lastOut = ""
            }
            // Salida de audio actual (audífonos, parlante Bluetooth, Chromecast o el teléfono)
            val (outName, outKind) = audioOutput(mm)
            val os = outName + outKind
            if (os != lastOut) {
                lastOut = os
                chipIcon.set(outKind)
                chipText.text = outName
                chipText.visibility = if (outName.isEmpty()) View.GONE else View.VISIBLE
            }
            val acts = mm.controller.playbackState?.customActions?.take(2) ?: emptyList()
            val cs = acts.joinToString("|") { it.action + it.icon }
            if (cs != lastCustom) {
                lastCustom = cs
                customBox.removeAllViews()
                val res = try { ctx.packageManager.getResourcesForApplication(mm.pkg) } catch (_: Exception) { null }
                acts.forEach { a ->
                    val iv = ImageView(ctx).apply {
                        try { setImageDrawable(res?.getDrawable(a.icon, null)) } catch (_: Exception) { }
                        setColorFilter(Color.WHITE)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(9), dp(9), dp(9), dp(9))
                        contentDescription = a.name
                        setOnClickListener {
                            lastTouch = SystemClock.elapsedRealtime(); haptic()
                            shown?.media?.controller?.transportControls?.sendCustomAction(a, null)
                        }
                    }
                    customBox.addView(iv, LinearLayout.LayoutParams(dp(38), dp(38)).apply { leftMargin = dp(10) })
                }
            }
            val playingNow = steadyPlaying(mm)
            seek.playing = playingNow
            play.set(if (playingNow) GlyphView.Kind.PAUSE else GlyphView.Kind.PLAY)
            if (playingNow != wasPlaying) {
                wasPlaying = playingNow
                ValueAnimator.ofFloat(playBg.cornerRadius, dpf(if (playingNow) 16f else 24f)).apply {
                    duration = 350; interpolator = OvershootInterpolator(1.4f)
                    addUpdateListener { a -> playBg.cornerRadius = a.animatedValue as Float }
                    start()
                }
            }
            if (!dragging && mm.duration > 0) seek.progress = mm.livePosition().toFloat() / mm.duration
        }
        upd()
        return Pair(frame, upd)
    }

    /** Nombre e ícono de la salida de audio actual. */
    private fun audioOutput(m: MediaInfo): Pair<String, GlyphView.Kind> {
        try {
            if (m.controller.playbackInfo?.playbackType == android.media.session.MediaController.PlaybackInfo.PLAYBACK_TYPE_REMOTE)
                return Pair("Transmitiendo", GlyphView.Kind.CAST)
            val am = ctx.getSystemService(android.media.AudioManager::class.java)
            val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            val prefer = intArrayOf(26, 27, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET)
            for (t in prefer) {
                val dev = outs.firstOrNull { it.type == t } ?: continue
                val name = dev.productName?.toString()?.takeIf { it.isNotBlank() && it != android.os.Build.MODEL } ?: "Audífonos"
                return Pair(name, GlyphView.Kind.HEADPHONES)
            }
        } catch (_: Exception) { }
        return Pair("", GlyphView.Kind.PHONE)
    }

    /** Abre el selector de salida de audio del sistema (parlantes, Bluetooth, Chromecast). */
    private fun openOutputSwitcher() {
        if (Build.VERSION.SDK_INT >= 34) {
            try { if (android.media.MediaRouter2.getInstance(ctx).showSystemOutputSwitcher()) return } catch (_: Exception) { }
        }
        try {
            val i = Intent("com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG")
                .setPackage("com.android.systemui")
                .putExtra("package_name", shown?.media?.pkg ?: "")
            ctx.sendBroadcast(i)
        } catch (_: Exception) { }
    }

    private fun buildSystemCard(s: Show): Pair<View, (() -> Unit)?>? {
        val it = s.item ?: return null
        val n = it.notification ?: return null
        val box = FrameLayout(ctx)
        box.setPadding(dp(4), cameraGap(), dp(4), dp(10))
        val v = systemView(n, it.pkg, box) ?: return null
        box.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        var last: Notification? = n
        val upd: () -> Unit = {
            val cur = IslandBus.ongoing[s.key]?.notification
            if (cur != null && cur !== last) {
                last = cur
                systemView(cur, it.pkg, box)?.let { nv ->
                    box.removeAllViews()
                    box.addView(nv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
            }
        }
        return Pair(box, upd)
    }

    /** Todas las actividades a la vez, cada una en su tarjeta (la principal arriba, bajo la cámara). */
    private fun buildStack(first: Show, list: List<Show>, w: Int): Pair<View, (() -> Unit)?> {
        stackSig = list.joinToString { it.key }
        val ordered = listOf(first) + list.filter { it.key != first.key }
        val box = col()
        stackBox = box
        stackCards.clear()
        val ups = ArrayList<() -> Unit>()
        val gap = dp(10)
        val radius = dpf(30f) * prefs.roundPct / 100f
        ordered.forEachIndexed { i, pg ->
            val (v, u) = buildExpanded(pg, w)
            if (i > 0 && pg.type != ItemType.MEDIA) v.setPadding(v.paddingLeft, dp(16), v.paddingRight, v.paddingBottom)
            val card = SwipeDismissFrame(ctx).apply {
                canDismiss = { canDismiss(pg) }
                onTouched = { lastTouch = SystemClock.elapsedRealtime() }
                onDismiss = { _ -> dismissShow(pg) }
                onSwipeUp = { collapse() }
                background = GradientDrawable().apply { cornerRadius = radius; setColor(cardColor()) }
                clipToOutline = true
                isClickable = true
                // Tocar una tarjeta abre su app
                setOnClickListener {
                    lastTouch = SystemClock.elapsedRealtime()
                    shown = pg; shownKey = pg.key
                    openCurrent(); collapse()
                }
            }
            card.addView(v)
            card.tag = pg
            stackCards[pg.key] = card
            card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            box.addView(card, LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (i > 0) topMargin = gap })
            if (u != null) ups.add(u)
        }
        // Al quitar una tarjeta, la que se va se desvanece y las de abajo suben suavemente
        box.layoutTransition = android.animation.LayoutTransition().apply {
            setDuration(prefs.animMs.toLong().coerceAtLeast(200))
        }
        // Si no caben todas, se desplazan con el dedo
        val scroll = android.widget.ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setOnTouchListener { _, _ -> lastTouch = SystemClock.elapsedRealtime(); false }
            addView(box)
        }
        box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val fit = stackFit(box)
        val holder = FrameLayout(ctx)
        holder.addView(scroll, FrameLayout.LayoutParams(w, fit))
        stackScroll = scroll
        return Pair(holder, if (ups.isEmpty()) null else ({ ups.forEach { it() } }))
    }

    private var stackBox: LinearLayout? = null
    private var stackScroll: View? = null
    private val stackCards = HashMap<String, View>()

    /** Alto visible de la pila: solo tarjetas completas; las que no caben se ven deslizando. */
    private fun stackFit(box: LinearLayout): Int {
        val gap = dp(10)
        box.measure(View.MeasureSpec.makeMeasureSpec(wideW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val maxH = canvasH - dp(8)
        var fit = box.measuredHeight
        if (fit > maxH) {
            fit = 0
            var acc = 0
            for (i in 0 until box.childCount) {
                val bottom = acc + (if (i > 0) gap else 0) + box.getChildAt(i).measuredHeight
                if (bottom > maxH) break
                fit = bottom; acc = bottom
            }
            if (fit == 0) fit = maxH
        }
        return fit
    }

    /**
     * Quita una tarjeta de la pila abierta sin reconstruirla: las de abajo suben y la isla se ajusta,
     * sin que parezca que se cierra y se vuelve a abrir.
     */
    private fun removeStackCard(k: String): Boolean {
        val box = stackBox ?: return false
        val card = stackCards[k] ?: return false
        if (card.parent !== box || box.childCount <= 1) return false
        stackCards.remove(k)
        val wasFirst = box.indexOfChild(card) == 0
        box.removeView(card)
        // La nueva primera tarjeta queda bajo la cámara: necesita su espacio arriba
        if (wasFirst && box.childCount > 0) {
            val nf = box.getChildAt(0)
            (nf.layoutParams as? LinearLayout.LayoutParams)?.let { it.topMargin = 0; nf.layoutParams = it }
            val pg = nf.tag as? Show
            val inner = (nf as? ViewGroup)?.getChildAt(0)
            if (inner != null && pg?.type != ItemType.MEDIA)
                inner.setPadding(inner.paddingLeft, cameraGap() + dp(4), inner.paddingRight, inner.paddingBottom)
        }
        val first = box.getChildAt(0)?.tag as? Show
        if (shownKey == k || shownKey == null) { shown = first; shownKey = first?.key }
        val fit = stackFit(box)
        stackScroll?.let { sc ->
            val lp = sc.layoutParams
            lp.height = fit
            sc.layoutParams = lp
        }
        stackSig = pages().joinToString { it.key }
        animateTo(curW, fit, radiusFor(curW, fit, true))
        bg.alpha = 0
        return true
    }

    private fun buildExpanded(s: Show, w: Int): Pair<View, (() -> Unit)?> {
        if (s.type == ItemType.MEDIA) return buildMediaPlayer(s, w)
        if ((s.type == ItemType.TIMER || s.type == ItemType.LIVE) && prefs.b(Prefs.F_SYSVIEW)) {
            buildSystemCard(s)?.let { return it }
        }
        val c = col()
        c.setPadding(dp(18), cameraGap() + dp(4), dp(18), dp(16))
        var upd: (() -> Unit)? = null
        val grey = pal.islandSubtext
        val accent = accentFor(s)
        val btnBg = pal.islandTonal

        fun actionsRow(item: IslandItem, colorize: Boolean) {
            val acts = item.actions.filter { a -> a != item.replyAction && a.actionIntent != null }.take(3)
            if (acts.isEmpty()) return
            val ar = row()
            ar.setPadding(0, dp(14), 0, 0)
            acts.forEachIndexed { i, a ->
                val label = a.title?.toString() ?: ""
                val low = label.lowercase()
                val color = when {
                    !colorize -> btnBg
                    listOf("rechaz", "declin", "colg", "hang", "finaliz", "end", "cortar").any { low.contains(it) } -> RED
                    listOf("respond", "contest", "answer", "acept", "accept").any { low.contains(it) } -> GREEN
                    else -> btnBg
                }
                val p = pill(label, color) {
                    lastTouch = SystemClock.elapsedRealtime()
                    sendPI(a.actionIntent); haptic()
                    // En la pila: la notificación se quita y las demás siguen abiertas
                    if (stackMode && item.type == ItemType.NOTIFICATION) dismissShow(Show(item.key, item.type, item, null))
                    else if (!stackMode) collapse()
                }
                p.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (i > 0) leftMargin = dp(8)
                }
                ar.addView(p)
            }
            c.addView(ar)
        }

        when (s.type) {
            ItemType.MEDIA -> {}   // la música usa buildMediaPlayer (ver arriba)
            ItemType.NOTIFICATION -> {
                val it = s.item!!
                val head = row()
                head.addView(img(it.icon, dp(18), dpf(5f)))
                head.addView(tv(it.appName, 12.5f, grey).apply { setPadding(dp(8), 0, 0, 0) })
                head.addView(spacer())
                // Botón de cerrar: una X dentro de un círculo
                head.addView(TextView(ctx).apply {
                    text = "✕"
                    setTextColor(pal.islandText)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(btnBg) }
                    layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
                    contentDescription = "Descartar"
                    setOnClickListener {
                        lastTouch = SystemClock.elapsedRealtime()
                        dismissShow(s)
                    }
                })
                c.addView(head)
                val body = row()
                body.setPadding(0, dp(12), 0, 0)
                body.gravity = Gravity.TOP
                if (it.largeIcon != null) body.addView(img(it.largeIcon, dp(46)))
                val txt = col()
                txt.addView(tv(it.title, 16f, pal.islandText, bold = true, lines = 2))
                txt.addView(tv(it.text, 14f, grey, lines = 6).apply { setPadding(0, dp(4), 0, 0) })
                body.addView(weighted(txt, if (it.largeIcon != null) dp(12) else 0))
                c.addView(body)
                if (it.otpCode.isNotEmpty()) {
                    val otp = it.otpCode
                    val btn = row().apply {
                        gravity = Gravity.CENTER
                        setPadding(dp(16), dp(11), dp(16), dp(11))
                        background = GradientDrawable().apply { cornerRadius = dpf(22f); setColor(baseAccent()) }
                    }
                    btn.addView(CopyGlyph(ctx).apply { color = onAccentFor(baseAccent()); bg = 0 },
                        LinearLayout.LayoutParams(dp(18), dp(18)).apply { rightMargin = dp(8) })
                    btn.addView(tv("Copiar código  $otp", 15f, onAccentFor(baseAccent()), bold = true))
                    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    lp.topMargin = dp(14)
                    btn.layoutParams = lp
                    btn.isClickable = true
                    btn.setOnClickListener { lastTouch = SystemClock.elapsedRealtime(); copyCode(otp) }
                    c.addView(btn)
                }
                actionsRow(it, false)
                val ra = it.replyAction
                if (ra != null) {
                    val rr = row()
                    rr.setPadding(0, dp(12), 0, 0)
                    val et = EditText(ctx).apply {
                        hint = "Responder…"
                        setHintTextColor(0xFF77777A.toInt())
                        setTextColor(pal.islandText)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        background = GradientDrawable().apply { setColor(btnBg); cornerRadius = dpf(22f) }
                        setPadding(dp(16), dp(10), dp(16), dp(10))
                        maxLines = 3
                        imeOptions = EditorInfo.IME_ACTION_SEND
                        inputType = EditorInfo.TYPE_CLASS_TEXT or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES or EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE
                    }
                    val send = {
                        val msg = et.text.toString().trim()
                        if (msg.isNotEmpty()) {
                            sendReply(ra, msg); haptic()
                            hideKeyboard(et)
                            if (stackMode) dismissShow(s) else collapse()
                        }
                    }
                    et.setOnTouchListener { v, ev ->
                        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                            lastTouch = SystemClock.elapsedRealtime()
                            setFocusable(true)
                            v.post {
                                v.requestFocus()
                                ctx.getSystemService(InputMethodManager::class.java).showSoftInput(v, 0)
                            }
                        }
                        false
                    }
                    et.setOnEditorActionListener { _, id, _ ->
                        if (id == EditorInfo.IME_ACTION_SEND) { send(); true } else false
                    }
                    rr.addView(weighted(et))
                    rr.addView(pill("Enviar", accent, onAccentFor(accent)) { send() }.apply {
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) }
                    })
                    c.addView(rr)
                    replyField = et
                }
            }

            ItemType.CALL -> {
                val it = s.item!!
                val top = row()
                top.addView(img(it.largeIcon ?: it.icon, dp(52)))
                val txt = col()
                txt.addView(tv(it.title.ifEmpty { "Llamada" }, 17f, pal.islandText, bold = true))
                if (it.showChrono) txt.addView(chrono(it, 14f, GREEN).apply { setPadding(0, dp(4), 0, 0) })
                else txt.addView(tv(it.text.ifEmpty { "Llamada entrante" }, 14f, grey).apply { setPadding(0, dp(4), 0, 0) })
                top.addView(weighted(txt, dp(14)))
                c.addView(top)
                actionsRow(it, true)
            }

            ItemType.TIMER -> {
                // Tiempo grande con su etiqueta a la izquierda; acciones en círculos a la derecha
                val it = s.item!!
                val body = row().apply { gravity = Gravity.CENTER_VERTICAL }
                val txt = col()
                txt.addView(liveValue(it, if (it.countDown) ORANGE else pal.islandText, 34f))
                val label = when {
                    it.pausedMs >= 0 -> "En pausa"
                    it.countDown -> "Tiempo restante"
                    else -> "Tiempo transcurrido"
                }
                txt.addView(tv(label, 12.5f, grey).apply { setPadding(0, dp(2), 0, 0) })
                body.addView(weighted(txt))
                val acts = it.actions.filter { a -> a.actionIntent != null }.take(3)
                acts.forEachIndexed { idx, a ->
                    val l = a.title?.toString()?.lowercase() ?: ""
                    val kind = when {
                        listOf("paus").any { l.contains(it) } -> ActionCircle.Kind.PAUSE
                        listOf("reanud", "resume", "inici", "start", "continu").any { l.contains(it) } -> ActionCircle.Kind.PLAY
                        listOf("vuelta", "lap", "parcial").any { l.contains(it) } -> ActionCircle.Kind.FLAG
                        listOf("restabl", "reset", "reinic", "repet").any { l.contains(it) } -> ActionCircle.Kind.RESET
                        listOf("borr", "elimin", "cancel", "stop", "deten", "cerr", "descart", "dismiss", "delete", "quitar").any { l.contains(it) } -> ActionCircle.Kind.CLOSE
                        else -> null
                    }
                    val v: View = if (kind != null) ActionCircle(ctx, kind).apply {
                        when (kind) {
                            ActionCircle.Kind.PAUSE, ActionCircle.Kind.PLAY -> { bg = 0xFF263A5E.toInt(); fg = 0xFFD6E3FF.toInt() }
                            ActionCircle.Kind.FLAG, ActionCircle.Kind.RESET -> { bg = 0xFFD9DEE6.toInt(); fg = 0xFF1C1C1E.toInt() }
                            ActionCircle.Kind.CLOSE -> { bg = 0xFF2C2C2E.toInt(); fg = 0xFFFFFFFF.toInt() }
                        }
                        contentDescription = a.title
                    } else pill(a.title?.toString() ?: "", btnBg) {}
                    v.setOnClickListener {
                        lastTouch = SystemClock.elapsedRealtime()
                        sendPI(a.actionIntent); haptic()
                    }
                    body.addView(v, if (kind != null) LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(if (idx == 0) 12 else 8) }
                        else LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) })
                }
                c.addView(body)
            }

            ItemType.LIVE -> {
                val it = s.item!!
                val head = row()
                head.addView(img(it.icon, dp(18), dpf(5f)))
                head.addView(tv(it.appName, 12.5f, grey).apply { setPadding(dp(8), 0, 0, 0) })
                head.addView(spacer())
                head.addView(liveValue(it, accent, 15f))
                c.addView(head)
                val body = row()
                body.setPadding(0, dp(10), 0, 0)
                val txt = col()
                txt.addView(tv(it.title, 17f, pal.islandText, bold = true, lines = 2))
                if (it.text.isNotEmpty()) txt.addView(tv(it.text, 14f, grey, lines = 3).apply { setPadding(0, dp(4), 0, 0) })
                body.addView(weighted(txt))
                if (it.largeIcon != null) body.addView(img(it.largeIcon, dp(56), dpf(14f)).apply {
                    (layoutParams as LinearLayout.LayoutParams).leftMargin = dp(12)
                })
                c.addView(body)
                if (it.progressMax > 0) {
                    val pb = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                        progressTintList = android.content.res.ColorStateList.valueOf(accent)
                        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(pal.islandTonal)
                        max = 1000
                    }
                    c.addView(pb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)).apply { topMargin = dp(12) })
                    upd = {
                        val cur = IslandBus.ongoing[s.key] ?: it
                        if (cur.progressMax > 0) pb.progress = (cur.progress.coerceAtLeast(0) * 1000L / cur.progressMax).toInt()
                    }
                    upd()
                }
                actionsRow(it, false)
            }

            ItemType.PROGRESS -> {
                val it = s.item!!
                val head = row()
                head.addView(img(it.icon, dp(18), dpf(5f)))
                head.addView(tv(it.appName, 12.5f, grey).apply { setPadding(dp(8), 0, 0, 0) })
                c.addView(head)
                c.addView(tv(it.title, 16f, pal.islandText, bold = true, lines = 2).apply { setPadding(0, dp(10), 0, 0) })
                if (it.text.isNotEmpty()) c.addView(tv(it.text, 13.5f, grey, lines = 2).apply { setPadding(0, dp(4), 0, 0) })
                val pb = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                    progressTintList = android.content.res.ColorStateList.valueOf(accent)
                    max = 1000
                }
                c.addView(pb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)).apply { topMargin = dp(10) })
                upd = {
                    val cur = IslandBus.ongoing[s.key] ?: it
                    pb.isIndeterminate = cur.progress < 0 || cur.progressMax <= 0
                    if (!pb.isIndeterminate) pb.progress = cur.progress * 1000 / cur.progressMax
                }
                upd()
                actionsRow(it, false)
            }

            ItemType.TORCH -> {
                // Como la referencia: título, intensidad y barra ondulada a la izquierda; botón rojo a la derecha
                val body = row().apply { gravity = Gravity.CENTER_VERTICAL }
                val left = col()
                left.addView(tv("Linterna", 17f, pal.islandText, bold = true))
                val sub = tv("", 13.5f, pal.islandText).apply { alpha = 0.85f; setPadding(0, dp(2), 0, 0) }
                left.addView(sub)
                val adjustable = SysWatch.torchMax > 1
                fun subText() { sub.text = if (adjustable) "${SysWatch.torchPercent()}% de intensidad" else "Encendida" }
                subText()
                if (adjustable) {
                    var lastSet = 0L
                    val slider = WavySlider(ctx).apply {
                        // Colores del tema: Material You (como los ajustes rápidos) o el acento elegido
                        val ac = baseAccent()
                        colors = if (prefs.b(Prefs.F_MY) && Build.VERSION.SDK_INT >= 31)
                            intArrayOf(pal.a1_100, pal.a1_200, pal.a3_200)
                        else intArrayOf(Palette.blend(ac, Color.WHITE, 0.45f), ac, Palette.blend(ac, Color.BLACK, 0.15f))
                        track = Palette.blend(Color.BLACK, pal.islandText, 0.25f)
                        fraction = (SysWatch.torchLevel - 1f) / (SysWatch.torchMax - 1f)
                        onChange = { f, done ->
                            lastTouch = SystemClock.elapsedRealtime()
                            val lvl = 1 + Math.round(f * (SysWatch.torchMax - 1))
                            val now = SystemClock.elapsedRealtime()
                            if (done || now - lastSet > 80) { lastSet = now; SysWatch.setTorchLevel(lvl); subText() }
                        }
                    }
                    left.addView(slider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(28)).apply { topMargin = dp(8) })
                }
                body.addView(weighted(left))
                val power = PowerButton(ctx).apply {
                    // Rojo de la referencia: fondo rojo oscuro con el ícono rosado claro
                    bg = 0xFFB3343B.toInt(); fg = 0xFFFFD9D9.toInt()
                    contentDescription = "Apagar linterna"
                    setOnClickListener { lastTouch = SystemClock.elapsedRealtime(); haptic(); SysWatch.setTorch(false) }
                }
                body.addView(power, LinearLayout.LayoutParams(dp(46), dp(46)).apply { leftMargin = dp(16) })
                c.addView(body)
                upd = { subText() }
            }

            ItemType.RECORDING -> {
                // "● Grabando" pequeño en rojo, el tiempo grande y las barras rojas a la derecha
                val it = s.item!!
                val body = row().apply { gravity = Gravity.CENTER_VERTICAL }
                val txt = col()
                txt.addView(tv("●  Grabando", 12f, RED))
                txt.addView(chrono(it, 32f, pal.islandText).apply { setPadding(0, dp(2), 0, 0) })
                body.addView(txt)
                body.addView(RecBarsView(ctx).apply {
                    color = RED; barW = dpf(2.2f); gap = dpf(2.2f)
                }, LinearLayout.LayoutParams(0, dp(30), 1f).apply { leftMargin = dp(16); topMargin = dp(14) })
                c.addView(body)
            }

            ItemType.NAV -> {
                val it = s.item!!
                val body = row()
                val ic = img(it.largeIcon ?: it.icon, dp(46), dpf(12f))
                if (it.largeIcon != null) ic.scaleType = ImageView.ScaleType.FIT_CENTER
                body.addView(ic)
                val txt = col().apply { setPadding(dp(12), 0, 0, 0) }
                val line1 = tv("", 17f, pal.islandText, bold = true, lines = 2)
                val line2 = tv("", 13.5f, grey, lines = 2)
                txt.addView(line1); txt.addView(line2)
                body.addView(weighted(txt))
                c.addView(body)
                val pb = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                    progressTintList = android.content.res.ColorStateList.valueOf(BLUE)
                    progressBackgroundTintList = android.content.res.ColorStateList.valueOf(pal.islandTonal)
                    max = 1000
                }
                c.addView(pb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)).apply { topMargin = dp(12) })
                val exit = it.actions.firstOrNull { a ->
                    val l = a.title?.toString()?.lowercase() ?: ""
                    listOf("salir", "exit", "detener", "stop", "finaliz", "end", "terminar", "cerrar").any { l.contains(it) }
                }
                if (exit?.actionIntent != null) {
                    c.addView(pill("✕  " + exit.title, pal.islandTonal) {
                        lastTouch = SystemClock.elapsedRealtime()
                        sendPI(exit.actionIntent); haptic(); collapse()
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12) })
                }
                upd = {
                    val cur = IslandBus.ongoing[s.key] ?: it
                    val d = navDistance(cur); val ins = navInstruction(cur)
                    line1.text = if (ins.isNotEmpty() && ins != d) "$d · $ins" else d
                    line2.text = cur.subText.ifEmpty { if (cur.text != ins) cur.text else "" }
                    line2.visibility = if (line2.text.isEmpty()) View.GONE else View.VISIBLE
                    if (cur.largeIcon != null) ic.setImageDrawable(cur.largeIcon)
                    pb.visibility = if (cur.progressMax > 0) View.VISIBLE else View.GONE
                    if (cur.progressMax > 0) pb.progress = (cur.progress.coerceAtLeast(0) * 1000L / cur.progressMax).toInt()
                }
                upd()
            }

            ItemType.CHARGING -> {
                val card = FrameLayout(ctx)
                val waves = ChargeWavesView(ctx).apply { level = s.item?.level ?: IslandBus.batteryLevel }
                card.addView(waves, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                val content = row().apply { setPadding(dp(18), dp(14), dp(18), dp(14)) }
                val shadow = { v: TextView -> v.setShadowLayer(dpf(3f), 0f, dpf(1f), 0x55000000) ; v }
                val left = col()
                left.addView(shadow(tv("Cargando", 14f, Color.WHITE, bold = true)))
                val pct = shadow(tv("", 38f, Color.WHITE, bold = true))
                left.addView(pct)
                val until = shadow(tv("", 12.5f, Color.WHITE))
                left.addView(until)
                content.addView(weighted(left))
                val right = col().apply { gravity = Gravity.END }
                val volts = shadow(tv("", 14f, Color.WHITE, bold = true))
                val watts = shadow(tv("", 14f, Color.WHITE, bold = true))
                val temp = shadow(tv("", 14f, Color.WHITE, bold = true))
                right.addView(watts); right.addView(volts.apply { setPadding(0, dp(6), 0, 0) }); right.addView(temp.apply { setPadding(0, dp(6), 0, 0) })
                content.addView(right)
                card.addView(content)
                c.addView(card)
                upd = {
                    val st = chargeStats()
                    waves.level = st.level
                    pct.text = "${st.level}%"
                    until.text = when {
                        st.level >= 100 -> "Carga completa"
                        st.minutesLeft > 0 -> "${fmtMinutes(st.minutesLeft)} para carga completa"
                        else -> "Calculando tiempo…"
                    }
                    volts.text = if (st.volts > 0) String.format("%.1f V", st.volts) else ""
                    watts.text = if (st.watts > 0.05) String.format("%.1f W", st.watts) else ""
                    temp.text = if (st.tempC > 0) String.format("%.1f °C", st.tempC) else ""
                }
                upd()
            }

            ItemType.LOWBAT -> {
                val it = s.item!!
                val top = row()
                top.addView(tv("${it.level}%", 38f, accent, bold = true))
                top.addView(tv(if (s.type == ItemType.CHARGING) "  Cargando" else "  Batería baja", 16f, pal.islandText))
                c.addView(top)
                val pb = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
                    progressTintList = android.content.res.ColorStateList.valueOf(accent)
                    max = 100; progress = it.level
                }
                c.addView(pb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(16)).apply { topMargin = dp(10) })
            }
        }
        return Pair(c, upd)
    }

    companion object {
        /** Tiempo que un cambio automático debe mantenerse antes de que la isla reaccione. */
        const val SETTLE_MS = 700L

        /** Notificaciones que se guardan como tarjetas para el carrusel y la pila. */
        const val MAX_RECENT = 8

        /** Cuánto se queda la música en la isla después de pausarla. */
        const val PAUSED_LINGER_MS = 30_000L

        /** Avisos del propio sistema (batería, ajustes…): no entran al carrusel ni dividen el contorno. */
        val SYSTEM_PKGS = setOf(
            "android", "com.android.systemui", "com.android.settings", "com.google.android.settings.intelligence",
            "com.android.shell", "com.google.android.apps.turbo", "com.android.phone", "com.google.android.gms",
            "com.android.vending"
        )
        const val GREEN = 0xFF34C759.toInt()
        const val ORANGE = 0xFFFF9F0A.toInt()
        const val RED = 0xFFFF453A.toInt()
        const val BLUE = 0xFF5B9CFF.toInt()
    }
}
