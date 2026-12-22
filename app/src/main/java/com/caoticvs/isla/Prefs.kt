package com.caoticvs.isla

import android.content.Context
import android.content.SharedPreferences

/** Todos los ajustes de la isla, guardados en el teléfono. */
class Prefs(context: Context) {
    val sp: SharedPreferences = context.applicationContext
        .getSharedPreferences("isla", Context.MODE_PRIVATE)

    companion object {
        const val ENABLED = "enabled"
        const val F_NOTIF = "f_notif"
        const val F_MEDIA = "f_media"
        const val F_CALL = "f_call"
        const val F_TIMER = "f_timer"
        const val F_CHARGE = "f_charge"
        const val F_PROGRESS = "f_progress"
        const val F_LOWBAT = "f_lowbat"
        const val F_REPLY = "f_reply"
        const val F_HAPTIC = "f_haptic"
        const val F_ART_COLOR = "f_art_color"
        const val F_MY = "f_my"
        const val F_RING = "f_ring"
        const val F_LIVE = "f_live"
        const val F_REACTIVE = "f_reactive"
        const val F_TRANSPARENT = "f_transparent"
        const val F_TAB_ICON = "f_tab_icon"
        const val F_SYSVIEW = "f_sysview"
        const val F_TIMER_RING = "f_timer_ring"
        const val CAM_ADJ = "cam_adj"
        const val LOCK_MODE = "lock_mode"
        const val F_RING_AUTO = "f_ring_auto"
        const val F_TAP_SHADE = "f_tap_shade"
        const val F_TORCH = "f_torch"
        const val F_REC = "f_rec"
        const val F_NAV = "f_nav"
        const val F_STACK = "f_stack"
        const val F_BLUR = "f_blur"
        const val F_OTP = "f_otp"
        const val RING_W = "ring_w"
        const val HIDE_IDLE = "hide_idle"
        const val HIDE_LANDSCAPE = "hide_landscape"
        const val W = "w"
        const val H = "h"
        const val Y = "y"
        const val X = "x"
        const val ROUND = "round"
        const val COMPACT_EXTRA = "compact_extra"
        const val NOTIF_SECS = "notif_secs"
        const val ANIM = "anim"
        const val BOUNCE = "bounce"
        const val COLOR = "color"
        const val ACCENT = "accent"
        const val BLACKLIST = "blacklist"
        const val CALIBRATE = "calibrate"
    }

    fun b(key: String, def: Boolean = true) = sp.getBoolean(key, def)
    fun i(key: String, def: Int) = sp.getInt(key, def)
    fun put(key: String, v: Boolean) = sp.edit().putBoolean(key, v).apply()
    fun put(key: String, v: Int) = sp.edit().putInt(key, v).apply()

    val enabled get() = b(ENABLED)
    val widthDp get() = i(W, 96)
    val heightDp get() = i(H, 32)
    val yDp get() = i(Y, 0)
    val xDp get() = i(X, 0)
    val roundPct get() = i(ROUND, 100)
    val compactExtraDp get() = i(COMPACT_EXTRA, 50)
    val notifSecs get() = i(NOTIF_SECS, 5)
    val animMs get() = i(ANIM, 380)
    val bounce get() = i(BOUNCE, 0)
    val color get() = i(COLOR, 0xFF000000.toInt())
    val accent get() = i(ACCENT, 0xFF7CF29A.toInt())
    val calibrate get() = b(CALIBRATE, false)

    var blacklist: Set<String>
        get() = sp.getStringSet(BLACKLIST, emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet(BLACKLIST, HashSet(v)).apply()
}
