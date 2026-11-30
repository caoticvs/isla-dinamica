package com.caoticvs.isla

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var list: LinearLayout
    private val permRows = ArrayList<() -> Unit>()

    private lateinit var pal: Palette
    private var BG = 0
    private var CARD = 0
    private var GREY = 0
    private var ACCENT = 0
    private var TEXT = 0

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        actionBar?.hide()
        pal = Palette(this, true)
        BG = pal.background; CARD = pal.surface; GREY = pal.onSurfaceVariant; ACCENT = pal.primary; TEXT = pal.onSurface
        window.statusBarColor = BG
        window.navigationBarColor = BG
        if (Build.VERSION.SDK_INT >= 30 && !pal.dark) {
            val f = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(f, f)
        }

        val scroll = ScrollView(this).apply { setBackgroundColor(BG); isFillViewport = true }
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(56), dp(18), dp(40))
        }
        scroll.addView(list)
        setContentView(scroll)
        build()
    }

    override fun onResume() {
        super.onResume()
        prefs.put(Prefs.CALIBRATE, true)
        permRows.forEach { it() }
    }

    override fun onPause() {
        prefs.put(Prefs.CALIBRATE, false)
        super.onPause()
    }

    // ------------------------------------------------------------ permisos

    private fun notifOk(): Boolean {
        val s = Settings.Secure.getString(contentResolver, "enabled_notification_listeners") ?: return false
        return s.contains(packageName)
    }

    private fun accOk(): Boolean {
        val s = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return s.contains("$packageName/")
    }

    private fun batteryOk(): Boolean =
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

    private fun open(i: Intent) {
        try { startActivity(i) } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) { }
        }
    }

    // ------------------------------------------------------------ interfaz

    private fun text(t: String, sp: Float, color: Int = TEXT, bold: Boolean = false) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        typeface = Palette.font(medium = bold, display = sp >= 20f)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { setColor(CARD); cornerRadius = dp(28).toFloat() }
        setPadding(dp(20), dp(10), dp(20), dp(10))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = dp(14) }
        list.addView(this)
    }

    private fun section(t: String) {
        list.addView(text(t.uppercase(), 12.5f, GREY, bold = true).apply {
            letterSpacing = 0.08f
            setPadding(dp(6), dp(12), 0, dp(8))
        })
    }

    private fun button(t: String, filled: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = t
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Palette.font(medium = true)
        setTextColor(if (filled) pal.onPrimary else pal.onTonal)
        setPadding(dp(20), dp(12), dp(20), dp(12))
        background = GradientDrawable().apply {
            setColor(if (filled) pal.primary else pal.tonal); cornerRadius = dp(24).toFloat()
        }
        setOnClickListener { onClick() }
    }

    private fun permRow(parent: LinearLayout, title: String, desc: String, ok: () -> Boolean, action: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val status = text("", 18f, ACCENT, bold = true).apply { minWidth = dp(30) }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(title, 15.5f, bold = true))
        col.addView(text(desc, 13f, GREY).apply { setPadding(0, dp(2), dp(8), 0) })
        val btn = button("Activar", true, action)
        row.addView(status)
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(btn)
        parent.addView(row)
        val refresh = {
            val good = ok()
            status.text = if (good) "✓" else "•"
            status.setTextColor(if (good) ACCENT else (if (pal.dark) 0xFFFFB4AB.toInt() else 0xFFBA1A1A.toInt()))
            btn.visibility = if (good) View.GONE else View.VISIBLE
        }
        refresh()
        permRows.add(refresh)
    }

    private fun toggle(parent: LinearLayout, title: String, key: String, def: Boolean = true, desc: String? = null) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(title, 15.5f))
        if (desc != null) col.addView(text(desc, 12.5f, GREY).apply { setPadding(0, dp(2), dp(8), 0) })
        val sw = Switch(this).apply {
            isChecked = prefs.b(key, def)
            setOnCheckedChangeListener { _, v -> prefs.put(key, v) }
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = android.content.res.ColorStateList(states, intArrayOf(pal.onPrimary, pal.outline))
            trackTintList = android.content.res.ColorStateList(states, intArrayOf(pal.primary, if (pal.dark) pal.n1_800 else pal.n1_100))
            trackTintMode = android.graphics.PorterDuff.Mode.SRC
        }
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        parent.addView(row)
    }

    private fun slider(parent: LinearLayout, title: String, key: String, min: Int, max: Int, def: Int, unit: String) {
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val value = text("", 14f, ACCENT, bold = true)
        head.addView(text(title, 15.5f), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(value)
        val sb = SeekBar(this).apply {
            this.max = max - min
            progress = prefs.i(key, def) - min
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(pal.outline)
            setPadding(dp(4), dp(10), dp(4), dp(10))
        }
        value.text = "${prefs.i(key, def)}$unit"
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                value.text = "${p + min}$unit"
                if (fromUser) prefs.put(key, p + min)
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        parent.addView(head)
        parent.addView(sb)
    }

    private fun swatches(parent: LinearLayout, title: String, key: String, def: Int, colors: List<Int>) {
        parent.addView(text(title, 15.5f).apply { setPadding(0, dp(12), 0, dp(8)) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, 0, 0, dp(8)) }
        val dots = ArrayList<View>()
        fun paint() {
            val cur = prefs.i(key, def)
            dots.forEachIndexed { i, v ->
                (v.background as GradientDrawable).setStroke(dp(if (colors[i] == cur) 3 else 1),
                    if (colors[i] == cur) ACCENT else pal.outline)
            }
        }
        colors.forEach { c ->
            val v = View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34)).apply { rightMargin = dp(10) }
                setOnClickListener { prefs.put(key, c); paint() }
            }
            dots.add(v); row.addView(v)
        }
        paint()
        parent.addView(row)
    }

    private fun build() {
        list.addView(text("Isla Dinámica", 30f, bold = true))
        list.addView(text("Todo gratis y sin anuncios. Mientras esta pantalla está abierta, la isla muestra un borde para que la cuadres con tu cámara.", 14f, GREY).apply {
            setPadding(0, dp(6), 0, dp(10))
        })

        section("1 · Permisos")
        val p = card()
        if (Build.VERSION.SDK_INT >= 33) {
            p.addView(text("En Android 13 o superior, si los interruptores salen bloqueados (\"Ajuste restringido\"): toca el botón de abajo, luego los 3 puntos ⋮ arriba a la derecha y \"Permitir ajustes restringidos\".", 13f, if (pal.dark) pal.a3_200 else pal.onSurfaceVariant).apply {
                setPadding(0, dp(8), 0, dp(4))
            })
            p.addView(button("Abrir información de la app", false) {
                open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) }
            })
        }
        permRow(p, "Acceso a notificaciones", "Para mostrar mensajes, música, llamadas y temporizadores.", ::notifOk) {
            open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        permRow(p, "Accesibilidad", "Busca \"Isla Dinámica\" en Apps instaladas y actívala. Es lo que dibuja la isla sobre la barra de estado.", ::accOk) {
            open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        permRow(p, "Sin límite de batería", "Evita que el sistema cierre la isla en segundo plano.", ::batteryOk) {
            open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }

        val test = card()
        toggle(test, "Isla activada", Prefs.ENABLED)
        test.addView(button("Probar una notificación", true) {
            if (!accOk()) {
                AlertDialog.Builder(this).setMessage("Primero activa el permiso de Accesibilidad.").setPositiveButton("OK", null).show()
                return@button
            }
            IslandBus.pushTransient(
                IslandItem(
                    key = "test" + System.currentTimeMillis(), type = ItemType.NOTIFICATION, pkg = packageName,
                    appName = "Isla Dinámica", icon = applicationInfo.loadIcon(packageManager),
                    title = "¡Así se ve un aviso!",
                    text = "Tócalo para expandir, desliza hacia arriba para descartarlo o mantén presionado para abrir la app."
                )
            )
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4); bottomMargin = dp(10)
            }
        })

        section("2 · Posición y tamaño")
        val g = card()
        slider(g, "Ancho", Prefs.W, 40, 220, 96, " dp")
        slider(g, "Alto", Prefs.H, 18, 60, 32, " dp")
        slider(g, "Posición vertical", Prefs.Y, 0, 80, 8, " dp")
        slider(g, "Posición horizontal", Prefs.X, -180, 180, 0, " dp")
        slider(g, "Ancho extra con actividad", Prefs.COMPACT_EXTRA, 40, 240, 110, " dp")
        slider(g, "Redondez", Prefs.ROUND, 0, 100, 100, " %")

        section("3 · Funciones")
        val f = card()
        toggle(f, "Notificaciones", Prefs.F_NOTIF, desc = "WhatsApp, mensajes, correos…")
        toggle(f, "Responder desde la isla", Prefs.F_REPLY, desc = "Escribe la respuesta sin abrir la app")
        toggle(f, "Música", Prefs.F_MEDIA, desc = "Portada, ondas, controles y barra de progreso. Desliza a los lados para cambiar de canción")
        toggle(f, "Llamadas", Prefs.F_CALL, desc = "Contestar, colgar y duración de la llamada")
        toggle(f, "Temporizadores y cronómetros", Prefs.F_TIMER, desc = "Del reloj, grabadoras, navegación…")
        toggle(f, "Descargas y progreso", Prefs.F_PROGRESS)
        toggle(f, "Animación de carga", Prefs.F_CHARGE)
        toggle(f, "Aviso de batería baja", Prefs.F_LOWBAT)
        toggle(f, "Isla doble", Prefs.F_DUAL, desc = "Una burbuja al lado cuando hay dos actividades. Tócala para alternar")
        toggle(f, "Vibración", Prefs.F_HAPTIC)

        section("4 · Estilo y animación")
        val s = card()
        toggle(s, "Colores Material You", Prefs.F_MY, desc = if (Build.VERSION.SDK_INT >= 31)
            "Toma los colores de tu fondo de pantalla, como el resto del sistema" else "Requiere Android 12 o superior")
        swatches(s, "Color de la isla", Prefs.COLOR, 0xFF000000.toInt(), listOf(
            0xFF000000.toInt(), 0xFF1C1C1E.toInt(), 0xFF0B1A33.toInt(), 0xFF22103A.toInt(), 0xFF0E2A1E.toInt(), 0xFF3A0E14.toInt()
        ))
        swatches(s, "Color de acento (sin Material You)", Prefs.ACCENT, 0xFF7CF29A.toInt(), listOf(
            0xFF7CF29A.toInt(), 0xFF64D2FF.toInt(), 0xFFBF5AF2.toInt(), 0xFFFF9F0A.toInt(), 0xFFFF375F.toInt(), 0xFFFFFFFF.toInt()
        ))
        toggle(s, "Teñir con la portada del álbum", Prefs.F_ART_COLOR, def = false, desc = "En música usa el color del álbum en lugar de Material You")
        slider(s, "Duración de la animación", Prefs.ANIM, 150, 900, 420, " ms")
        slider(s, "Rebote", Prefs.BOUNCE, 0, 100, 40, " %")
        slider(s, "Tiempo de cada aviso", Prefs.NOTIF_SECS, 2, 15, 5, " s")

        section("5 · Comportamiento")
        val b = card()
        toggle(b, "Ocultar cuando no hay nada", Prefs.HIDE_IDLE, def = false, desc = "Si no, queda una píldora negra sobre la cámara")
        toggle(b, "Ocultar en horizontal", Prefs.HIDE_LANDSCAPE, desc = "Videos y juegos")
        toggle(b, "Mostrar en la pantalla de bloqueo", Prefs.SHOW_LOCK)
        b.addView(button("Elegir apps que no aparecen", false) { pickApps() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8); bottomMargin = dp(10)
            }
        })

        list.addView(text("Gestos: toca para expandir · mantén presionado para abrir la app · desliza arriba para ocultar · desliza abajo para expandir · en música desliza a los lados para cambiar de canción.", 13f, GREY).apply {
            setPadding(dp(6), dp(6), dp(6), 0)
        })
    }

    private fun pickApps() {
        val h = Handler(Looper.getMainLooper())
        Thread {
            val pm = packageManager
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            val apps = pm.queryIntentActivities(i, PackageManager.MATCH_ALL)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .distinctBy { it.first }
                .filter { it.first != packageName }
                .sortedBy { it.second.lowercase() }
            h.post {
                val bl = prefs.blacklist.toMutableSet()
                val checked = apps.map { it.first in bl }.toBooleanArray()
                AlertDialog.Builder(this)
                    .setTitle("No mostrar en la isla")
                    .setMultiChoiceItems(apps.map { it.second }.toTypedArray(), checked) { _, w, c ->
                        if (c) bl.add(apps[w].first) else bl.remove(apps[w].first)
                    }
                    .setPositiveButton("Guardar") { _, _ -> prefs.blacklist = bl }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }.start()
    }
}
