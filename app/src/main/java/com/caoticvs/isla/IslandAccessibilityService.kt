package com.caoticvs.isla

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.BatteryManager
import android.view.accessibility.AccessibilityEvent

/** Servicio que dibuja la isla encima de todo (incluida la barra de estado). */
class IslandAccessibilityService : AccessibilityService() {

    private var controller: IslandController? = null
    private lateinit var prefs: Prefs
    private var lowWarned = false

    private val battery = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> controller?.setScreenOn(false)
                Intent.ACTION_SCREEN_ON -> controller?.setScreenOn(true)
                Intent.ACTION_POWER_CONNECTED -> {
                    lowWarned = false
                    if (prefs.b(Prefs.F_CHARGE)) {
                        IslandBus.pushTransient(
                            IslandItem(key = "charge", type = ItemType.CHARGING, pkg = packageName,
                                title = "Cargando", level = batteryLevel())
                        )
                    }
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = levelOf(i)
                    val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    if (plugged != IslandBus.charging || level != IslandBus.batteryLevel) {
                        IslandBus.charging = plugged
                        IslandBus.batteryLevel = level
                        // Mientras carga, la carga se queda en la isla (con el % al día)
                        if (plugged && prefs.b(Prefs.F_CHARGE)) {
                            IslandBus.putOngoing(IslandItem(key = "charge", type = ItemType.CHARGING, pkg = packageName,
                                title = "Cargando", level = level))
                        } else IslandBus.removeOngoing("charge")
                        IslandBus.changed()
                    }
                    if (!plugged && level in 1..15 && !lowWarned && prefs.b(Prefs.F_LOWBAT)) {
                        lowWarned = true
                        IslandBus.pushTransient(
                            IslandItem(key = "lowbat", type = ItemType.LOWBAT, pkg = packageName,
                                title = "Batería baja", level = level)
                        )
                    }
                    if (level > 20) lowWarned = false
                }
            }
        }
    }

    private fun levelOf(i: Intent?): Int {
        if (i == null) return 0
        val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val s = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        return if (l < 0 || s <= 0) 0 else l * 100 / s
    }

    fun batteryLevel(): Int = levelOf(registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)))

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = Prefs(this)
        controller = IslandController(this).also { it.start() }
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        registerReceiver(battery, f)
        SysWatch.start(this, prefs)
        prefs.sp.registerOnSharedPreferenceChangeListener(prefWatch)
    }

    private val prefWatch = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k == Prefs.F_TORCH || k == Prefs.F_REC) SysWatch.refresh()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.onConfigChanged(newConfig)
    }

    /** Android 18 limita la memoria de los servicios sin pantalla visible: soltamos lo que se puede recrear. */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        controller?.trimMemory()
    }

    private var shadeOpen = false

    /**
     * Detecta el panel de notificaciones: una ventana del sistema (System UI) que ocupa casi toda la pantalla.
     * Solo se mira el tipo, el tamaño y el paquete de las ventanas, nunca su contenido.
     */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val t = event?.eventType ?: return
        if (t != AccessibilityEvent.TYPE_WINDOWS_CHANGED && t != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val open = try {
            val screenH = resources.displayMetrics.heightPixels
            windows.any { w ->
                if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM) return@any false
                val r = android.graphics.Rect(); w.getBoundsInScreen(r)
                if (r.height() < screenH * 0.5f) return@any false
                val root = w.root
                val pkg = root?.packageName?.toString()
                @Suppress("DEPRECATION") root?.recycle()
                pkg == "com.android.systemui"
            }
        } catch (_: Exception) { false }
        // Con la pantalla bloqueada, la ventana del bloqueo también es del sistema: ahí no cuenta
        val locked = getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true
        val shade = open && !locked
        if (shade != shadeOpen) {
            shadeOpen = shade
            controller?.setShadeOpen(shade)
        }
    }
    override fun onInterrupt() { }

    override fun onDestroy() {
        try { unregisterReceiver(battery) } catch (_: Exception) { }
        try { prefs.sp.unregisterOnSharedPreferenceChangeListener(prefWatch) } catch (_: Exception) { }
        SysWatch.stop()
        controller?.stop()
        controller = null
        super.onDestroy()
    }
}
