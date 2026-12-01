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
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.onConfigChanged(newConfig)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) { }
    override fun onInterrupt() { }

    override fun onDestroy() {
        try { unregisterReceiver(battery) } catch (_: Exception) { }
        controller?.stop()
        controller = null
        super.onDestroy()
    }
}
