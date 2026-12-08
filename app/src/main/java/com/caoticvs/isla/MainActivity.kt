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

    private var reactiveSwitch: Switch? = null
    private var reactiveStatus: TextView? = null

    /** Ondas al ritmo de la música (opcional): avisa del gasto de batería y pide el permiso de audio. */
    private fun reactiveToggle(parent: LinearLayout) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(9), 0, dp(9))
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text("Ondas al ritmo de la música", 15.5f))
        col.addView(text("Consume más batería mientras suena música. Analiza el sonido que sale del teléfono; no graba ni usa el micrófono, pero Android pide el permiso de audio.", 12.5f, GREY).apply { setPadding(0, dp(2), dp(8), 0) })
        reactiveStatus = text("", 12.5f, ACCENT).apply { setPadding(0, dp(4), dp(8), 0) }
        col.addView(reactiveStatus)
        val granted = { checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
        val sw = Switch(this).apply {
            isChecked = prefs.b(Prefs.F_REACTIVE, false) && granted()
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = android.content.res.ColorStateList(states, intArrayOf(pal.onPrimary, pal.outline))
            trackTintList = android.content.res.ColorStateList(states, intArrayOf(pal.primary, if (pal.dark) pal.n1_800 else pal.n1_100))
            trackTintMode = android.graphics.PorterDuff.Mode.SRC
        }
        sw.setOnCheckedChangeListener { b, v ->
            if (!v) { prefs.put(Prefs.F_REACTIVE, false); return@setOnCheckedChangeListener }
            if (prefs.b(Prefs.F_REACTIVE, false)) return@setOnCheckedChangeListener
            b.isChecked = false
            AlertDialog.Builder(this)
                .setTitle("Ondas al ritmo de la música")
                .setMessage("Esta opción gasta más batería mientras suena música, porque analiza el sonido todo el tiempo. ¿La activas?")
                .setPositiveButton("Activar") { _, _ ->
                    if (granted()) { prefs.put(Prefs.F_REACTIVE, true); b.isChecked = true }
                    else requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 8)
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        reactiveSwitch = sw
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        parent.addView(row)
        refreshReactiveStatus()
    }

    /** Muestra si el analizador está recibiendo la música (se actualiza cada segundo). */
    private fun refreshReactiveStatus() {
        val tv = reactiveStatus ?: return
        tv.text = if (!prefs.b(Prefs.F_REACTIVE, false)) "" else "Estado: " + AudioLevels.status
        tv.postDelayed({ if (!isFinishing) refreshReactiveStatus() }, 1000)
    }

    private fun isXiaomi(): Boolean =
        listOf(Build.MANUFACTURER, Build.BRAND).any { it.equals("Xiaomi", true) || it.equals("Redmi", true) || it.equals("POCO", true) }

    /** Abre la primera pantalla de ajustes que exista en este teléfono. */
    private fun openFirst(vararg intents: Intent) {
        for (i in intents) {
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) { }
        }
        open(Intent(Settings.ACTION_SETTINGS))
    }

    /** Ayuda para teléfonos Xiaomi / Redmi / POCO con HyperOS. */
    private fun xiaomiSection() {
        section("Teléfonos Xiaomi (HyperOS)")
        val c = card()
        c.addView(text("HyperOS trae su propia isla. Ninguna app puede apagarla por su cuenta: hazlo tú en los ajustes para que no se encimen.", 13f, GREY).apply {
            setPadding(0, dp(8), 0, dp(6))
        })
        fun step(title: String, desc: String, action: () -> Unit) {
            c.addView(text(title, 15.5f, bold = true).apply { setPadding(0, dp(10), 0, 0) })
            c.addView(text(desc, 12.5f, GREY).apply { setPadding(0, dp(2), 0, dp(6)) })
            c.addView(button("Abrir", false, action).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) }
            })
        }
        step("1 · Apagar la isla de HyperOS",
            "En Notificaciones busca \"Hyper Island\" o \"Super Isla\" y apágala (o quita las apps de su lista).") {
            openFirst(Intent("android.settings.NOTIFICATION_SETTINGS"), Intent(Settings.ACTION_SETTINGS))
        }
        step("2 · Inicio automático",
            "Activa Isla Dinámica para que HyperOS no la cierre.") {
            openFirst(
                Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }
        step("3 · Batería sin restricciones",
            "En Ahorro de batería elige \"Sin restricciones\".") {
            openFirst(
                Intent("miui.intent.action.HIDDEN_APPS_CONFIG_ACTIVITY").putExtra("package_name", packageName)
                    .putExtra("package_label", applicationInfo.loadLabel(packageManager).toString()),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
            )
        }
        c.addView(text("Consejo: en la pantalla de apps recientes, mantén presionada Isla Dinámica y toca el candado.", 12.5f, GREY).apply {
            setPadding(0, dp(8), 0, dp(10))
        })
    }

    /** Fila que muestra la opción elegida y abre una lista para cambiarla. */
    private fun choice(parent: LinearLayout, title: String, key: String, def: Int, options: List<String>) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val value = text(options[prefs.i(key, def).coerceIn(0, options.size - 1)], 13f, ACCENT)
        row.addView(text(title, 15.5f))
        row.addView(value.apply { setPadding(0, dp(3), 0, 0) })
        row.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(options.toTypedArray(), prefs.i(key, def)) { d, w ->
                    prefs.put(key, w)
                    value.text = options[w]
                    d.dismiss()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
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
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" }
        list.addView(text("Versión $ver", 12.5f, GREY))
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
            postTest()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4); bottomMargin = dp(10)
            }
        })

        if (isXiaomi()) xiaomiSection()

        section("2 · Posición y tamaño")
        val g = card()
        slider(g, "Ajuste del contorno de la cámara", Prefs.CAM_ADJ, -16, 16, 0, " dp")
        g.addView(text("En 0 usa el tamaño del hueco que reporta tu teléfono. Si el anillo de color queda escondido en el borde negro de la cámara, súbelo; si queda muy separado, bájalo.", 12.5f, GREY).apply {
            setPadding(0, 0, 0, dp(6))
        })
        slider(g, "Ancho", Prefs.W, 40, 220, 96, " dp")
        slider(g, "Alto", Prefs.H, 18, 60, 32, " dp")
        slider(g, "Ajuste vertical", Prefs.Y, -30, 30, 0, " dp")
        slider(g, "Ajuste horizontal", Prefs.X, -60, 60, 0, " dp")
        g.addView(text("La isla se centra sola sobre la cámara. En 0 queda centrada; muévelos solo si quieres corregirla un poco.", 12.5f, GREY).apply {
            setPadding(0, 0, 0, dp(6))
        })
        slider(g, "Ancho extra con actividad", Prefs.COMPACT_EXTRA, 0, 240, 50, " dp")
        slider(g, "Redondez", Prefs.ROUND, 0, 100, 100, " %")

        section("3 · Notificaciones")
        val n = card()
        toggle(n, "Anillo de luz en la cámara", Prefs.F_RING, desc = "Al llegar una notificación se ilumina el hueco de la cámara y ves la notificación normal del sistema. Apagado: se muestra una tarjeta dentro de la isla")
        toggle(n, "Tocar la cámara abre las notificaciones", Prefs.F_TAP_SHADE, desc = "También deslizando hacia abajo desde la cámara")
        toggle(n, "Color automático según la app", Prefs.F_RING_AUTO, desc = "Toma el color del ícono (verde para WhatsApp, rojo para Gmail…). Apagado: usa Material You")
        slider(n, "Grosor del anillo", Prefs.RING_W, 2, 8, 3, " dp")
        n.addView(button("Elegir color del anillo por app", false) { pickRingApp() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8); bottomMargin = dp(10)
            }
        })

        section("4 · Funciones")
        val f = card()
        toggle(f, "Notificaciones", Prefs.F_NOTIF, desc = "WhatsApp, mensajes, correos…")
        toggle(f, "Responder desde la isla", Prefs.F_REPLY, desc = "Escribe la respuesta sin abrir la app")
        reactiveToggle(f)
        toggle(f, "Navegador: siempre el ícono de la pestaña", Prefs.F_TAB_ICON, def = false,
            desc = "Apagado: muestra la miniatura del video cuando el sitio la manda (YouTube) y el ícono de la pestaña cuando no (radios)")
        toggle(f, "Música", Prefs.F_MEDIA, desc = "Portada, ondas, controles y barra de progreso. Desliza a los lados para cambiar de canción")
        toggle(f, "Llamadas", Prefs.F_CALL, desc = "Contestar, colgar y duración de la llamada")
        toggle(f, "Temporizadores y cronómetros", Prefs.F_TIMER, desc = "Del reloj, grabadoras, navegación…")
        toggle(f, "Contorno de la cámara con progreso", Prefs.F_TIMER_RING, desc = "Música, video y descargas: se va llenando con el avance. Temporizador: se va borrando. Cronómetro: una estela da una vuelta por minuto")
        toggle(f, "Linterna", Prefs.F_TORCH, desc = "Se ve en la isla mientras está encendida. Ábrela para cambiar la intensidad o apagarla")
        toggle(f, "Grabación de audio", Prefs.F_REC, desc = "Cuando una app graba con el micrófono (notas de voz, grabadora): ondas rojas y tiempo")
        toggle(f, "Navegación", Prefs.F_NAV, desc = "Google Maps y Waze: distancia, siguiente giro, llegada y botón para salir")
        toggle(f, "Vista de pila", Prefs.F_STACK, desc = "Si hay varias cosas activas, al abrir la isla se ven todas como tarjetas, una debajo de otra. Apagado: se desliza entre ellas")
        toggle(f, "Actividades en vivo", Prefs.F_LIVE, desc = "Uber, Google Maps, entregas y demás apps con \"Actualizaciones en vivo\"")
        toggle(f, "Usar la vista del sistema al expandir", Prefs.F_SYSVIEW, desc = "Cronómetro, temporizador y actividades en vivo se ven igual que en el panel de notificaciones, con sus botones")
        f.addView(button("Quitar el chip junto al reloj", false) { chipHelp() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6); bottomMargin = dp(4)
            }
        })
        f.addView(button("Diagnóstico: ver notificaciones en curso", false) { showDump() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6); bottomMargin = dp(10)
            }
        })
        toggle(f, "Descargas y progreso", Prefs.F_PROGRESS)
        toggle(f, "Animación de carga", Prefs.F_CHARGE, desc = "Mientras carga, mantén presionada la isla para ver el %, el tiempo que falta, los vatios y la temperatura")
        toggle(f, "Aviso de batería baja", Prefs.F_LOWBAT)
        toggle(f, "Vibración", Prefs.F_HAPTIC)

        section("5 · Estilo y animación")
        val s = card()
        toggle(s, "Colores Material You", Prefs.F_MY, desc = if (Build.VERSION.SDK_INT >= 31)
            "Toma los colores de tu fondo de pantalla, como el resto del sistema" else "Requiere Android 12 o superior")
        toggle(s, "Fondo desenfocado al abrir", Prefs.F_BLUR, desc = "La isla abierta se ve translúcida y el resto de la pantalla se desenfoca, como al bajar el panel de notificaciones (Android 12 o superior)")
        toggle(s, "Isla transparente", Prefs.F_TRANSPARENT, def = false,
            desc = "Sin fondo negro en la isla compacta: solo se ven sus elementos y el contorno. Al abrirla, la tarjeta sigue siendo sólida para leerse bien")
        swatches(s, "Color de la isla", Prefs.COLOR, 0xFF000000.toInt(), listOf(
            0xFF000000.toInt(), 0xFF1C1C1E.toInt(), 0xFF0B1A33.toInt(), 0xFF22103A.toInt(), 0xFF0E2A1E.toInt(), 0xFF3A0E14.toInt()
        ))
        swatches(s, "Color de acento (sin Material You)", Prefs.ACCENT, 0xFF7CF29A.toInt(), listOf(
            0xFF7CF29A.toInt(), 0xFF64D2FF.toInt(), 0xFFBF5AF2.toInt(), 0xFFFF9F0A.toInt(), 0xFFFF375F.toInt(), 0xFFFFFFFF.toInt()
        ))
        toggle(s, "Teñir con la portada del álbum", Prefs.F_ART_COLOR, def = false, desc = "En música usa el color del álbum en lugar de Material You")
        slider(s, "Duración de la animación", Prefs.ANIM, 150, 900, 380, " ms")
        slider(s, "Rebote", Prefs.BOUNCE, 0, 100, 0, " %")
        slider(s, "Tiempo de cada aviso", Prefs.NOTIF_SECS, 2, 15, 5, " s")

        section("6 · Comportamiento")
        val b = card()
        toggle(b, "Ocultar cuando no hay nada", Prefs.HIDE_IDLE, def = false, desc = "Si no, queda una píldora negra sobre la cámara")
        toggle(b, "Ocultar en horizontal", Prefs.HIDE_LANDSCAPE, desc = "Videos y juegos")
        choice(b, "En la pantalla de bloqueo", Prefs.LOCK_MODE, 1, listOf(
            "Mostrar la isla completa",
            "Solo el anillo al llegar una notificación",
            "No mostrar nada"
        ))
        b.addView(button("Elegir apps que no aparecen", false) { pickApps() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8); bottomMargin = dp(10)
            }
        })

        list.addView(text("Gestos: toca para expandir · mantén presionado para abrir la app · desliza arriba para ocultar · desliza abajo para expandir · en música desliza a los lados para cambiar de canción.", 13f, GREY).apply {
            setPadding(dp(6), dp(6), dp(6), 0)
        })
    }

    private fun loadApps(done: (List<Pair<String, String>>) -> Unit) {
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
            h.post { done(apps) }
        }.start()
    }

    private val ringColors = listOf(
        "Automático" to 0,
        "Verde" to 0xFF34C759.toInt(), "Azul" to 0xFF0A84FF.toInt(), "Celeste" to 0xFF64D2FF.toInt(),
        "Morado" to 0xFFBF5AF2.toInt(), "Rosado" to 0xFFFF375F.toInt(), "Rojo" to 0xFFFF453A.toInt(),
        "Naranja" to 0xFFFF9F0A.toInt(), "Amarillo" to 0xFFFFD60A.toInt(), "Blanco" to 0xFFFFFFFF.toInt()
    )

    private fun pickRingApp() {
        loadApps { apps ->
            val labels = apps.map { (pkg, name) ->
                val c = prefs.sp.getInt("ring_$pkg", 0)
                if (c == 0) name else "$name  ●"
            }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Color del anillo por app")
                .setItems(labels) { _, w -> pickRingColor(apps[w].first, apps[w].second) }
                .setNegativeButton("Cerrar", null)
                .show()
        }
    }

    private fun pickRingColor(pkg: String, name: String) {
        val cur = prefs.sp.getInt("ring_$pkg", 0)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        var dialog: AlertDialog? = null
        ringColors.chunked(5).forEach { rowColors ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(8)) }
            rowColors.forEach { (label, c) ->
                val v = TextView(this).apply {
                    gravity = Gravity.CENTER
                    text = if (c == 0) "A" else ""
                    setTextColor(pal.onTonal)
                    typeface = Palette.font(medium = true)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (c == 0) pal.tonal else c)
                        setStroke(dp(if (c == cur) 3 else 1), if (c == cur) ACCENT else pal.outline)
                    }
                    contentDescription = label
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(12) }
                    setOnClickListener {
                        prefs.sp.edit().putInt("ring_$pkg", c).apply()
                        dialog?.dismiss()
                    }
                }
                row.addView(v)
            }
            box.addView(row)
        }
        box.addView(text("A = automático (color del ícono)", 12.5f, GREY).apply { setPadding(0, dp(6), 0, 0) })
        dialog = AlertDialog.Builder(this).setTitle(name).setView(box).setNegativeButton("Cancelar", null).show()
    }

    /** Publica una notificación real del sistema para probar el anillo o la tarjeta. */
    private fun postTest() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
            return
        }
        if (!notifOk()) {
            AlertDialog.Builder(this).setMessage("Activa también el Acceso a notificaciones.").setPositiveButton("OK", null).show()
            return
        }
        val nm = getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(
            android.app.NotificationChannel("prueba", "Pruebas", android.app.NotificationManager.IMPORTANCE_HIGH)
        )
        val pi = android.app.PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE)
        val n = android.app.Notification.Builder(this, "prueba")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("¡Así llega una notificación!")
            .setContentText("Mira el anillo alrededor de la cámara. Toca la cámara para abrir las notificaciones.")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        // Se publica con un pequeño retraso para que salgas de esta pantalla si quieres verla desde el inicio
        Handler(Looper.getMainLooper()).postDelayed({ nm.notify(77, n) }, 1200)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) postTest()
        if (requestCode == 8 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            prefs.put(Prefs.F_REACTIVE, true)
            reactiveSwitch?.isChecked = true
        }
    }

    /** Explica y abre el ajuste del sistema para quitar el chip de "Actualizaciones en vivo" de una app. */
    private fun chipHelp() {
        AlertDialog.Builder(this)
            .setTitle("Quitar el chip junto al reloj")
            .setMessage("Ese espacio junto al reloj es el chip de \"Actualizaciones en vivo\" de Android. Ninguna app puede ocultarlo, pero puedes apagarlo app por app; la isla lo seguirá mostrando igual.\n\nElige la app (por ejemplo Reloj o Uber) y en la pantalla que se abre apaga \"Actualizaciones en vivo\".")
            .setPositiveButton("Elegir app") { _, _ ->
                loadApps { apps ->
                    AlertDialog.Builder(this)
                        .setTitle("¿De qué app?")
                        .setItems(apps.map { it.second }.toTypedArray()) { _, w -> openLiveSettings(apps[w].first) }
                        .setNegativeButton("Cancelar", null)
                        .show()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun openLiveSettings(pkg: String) {
        val tries = listOf(
            Intent("android.settings.MANAGE_APP_PROMOTED_NOTIFICATIONS").putExtra(Settings.EXTRA_APP_PACKAGE, pkg),
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        )
        for (i in tries) {
            try { startActivity(i); return } catch (_: Exception) { }
        }
    }

    /** Datos de la cámara que informa este teléfono (para ajustar la isla en cada modelo). */
    private fun cameraInfo(): String {
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "?" }
        val sb = StringBuilder("■ Isla Dinámica ").append(ver).append("\n■ Teléfono: ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
            .append(" · Android ").append(Build.VERSION.RELEASE).append("\n")
        val dm = resources.displayMetrics
        sb.append("  pantalla=").append(dm.widthPixels).append("x").append(dm.heightPixels)
            .append("  densidad=").append(dm.density).append("\n")
        try {
            val cut = window.decorView.rootWindowInsets?.displayCutout
            if (cut == null) sb.append("  cámara: el sistema no informa recorte\n")
            else {
                sb.append("  boundingRects=").append(cut.boundingRects.joinToString()).append("\n")
                sb.append("  safeInsetTop=").append(cut.safeInsetTop).append("\n")
                if (Build.VERSION.SDK_INT >= 31) {
                    val p = cut.cutoutPath
                    if (p != null) {
                        val b = android.graphics.RectF()
                        @Suppress("DEPRECATION")
                        p.computeBounds(b, true)
                        sb.append("  cutoutPath=").append(b.toShortString()).append("\n")
                    } else sb.append("  cutoutPath=null\n")
                }
            }
        } catch (e: Exception) { sb.append("  error: ").append(e.message).append("\n") }
        sb.append("  ajustes: x=").append(prefs.xDp).append(" y=").append(prefs.yDp)
            .append(" contorno=").append(prefs.i(Prefs.CAM_ADJ, 0)).append("\n\n")
        return sb.toString()
    }

    private fun showDump() {
        val txt = cameraInfo() + NotifListener.dump()
        val tvw = TextView(this).apply {
            text = txt
            setTextIsSelectable(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.MONOSPACE
            setTextColor(TEXT)
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        AlertDialog.Builder(this)
            .setTitle("Notificaciones en curso")
            .setView(ScrollView(this).apply { addView(tvw) })
            .setPositiveButton("Copiar") { _, _ ->
                val cm = getSystemService(android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText("isla", txt))
            }
            .setNegativeButton("Cerrar", null)
            .show()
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
