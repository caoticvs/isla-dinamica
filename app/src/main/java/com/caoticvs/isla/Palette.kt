package com.caoticvs.isla

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build

/** Colores Material You (toma los tonos del fondo de pantalla) y tipografía estilo Pixel. */
class Palette(private val ctx: Context, useDynamic: Boolean = true) {

    private val dyn = useDynamic && Build.VERSION.SDK_INT >= 31
    val dark: Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun c(id: Int, fallback: Int): Int = if (dyn) ctx.getColor(id) else fallback

    // Tonos base
    val a1_100 get() = c(android.R.color.system_accent1_100, 0xFFD7F7DF.toInt())
    val a1_200 get() = c(android.R.color.system_accent1_200, 0xFF7CF29A.toInt())
    val a1_600 get() = c(android.R.color.system_accent1_600, 0xFF2E7D4A.toInt())
    val a1_800 get() = c(android.R.color.system_accent1_800, 0xFF0D3B1E.toInt())
    val a1_900 get() = c(android.R.color.system_accent1_900, 0xFF06240F.toInt())
    val a2_100 get() = c(android.R.color.system_accent2_100, 0xFFDDE5DB.toInt())
    val a2_200 get() = c(android.R.color.system_accent2_200, 0xFFBCC8BA.toInt())
    val a2_700 get() = c(android.R.color.system_accent2_700, 0xFF3C4A3D.toInt())
    val a2_800 get() = c(android.R.color.system_accent2_800, 0xFF263327.toInt())
    val a2_900 get() = c(android.R.color.system_accent2_900, 0xFF121E13.toInt())
    val a3_200 get() = c(android.R.color.system_accent3_200, 0xFF9FD0F0.toInt())
    val n1_10 get() = c(android.R.color.system_neutral1_10, 0xFFFBFDF7.toInt())
    val n1_50 get() = c(android.R.color.system_neutral1_50, 0xFFEFF1EB.toInt())
    val n1_100 get() = c(android.R.color.system_neutral1_100, 0xFFE1E3DE.toInt())
    val n1_800 get() = c(android.R.color.system_neutral1_800, 0xFF2E312E.toInt())
    val n1_900 get() = c(android.R.color.system_neutral1_900, 0xFF191C19.toInt())
    val n2_200 get() = c(android.R.color.system_neutral2_200, 0xFFC0C9BF.toInt())
    val n2_700 get() = c(android.R.color.system_neutral2_700, 0xFF414941.toInt())

    // Roles para la pantalla de ajustes (sigue el modo claro/oscuro del teléfono)
    val background get() = if (dark) n1_900 else n1_50
    val surface get() = if (dark) blend(n1_900, n1_800, 0.55f) else n1_10
    val onSurface get() = if (dark) n1_50 else n1_900
    val onSurfaceVariant get() = if (dark) n2_200 else n2_700
    val primary get() = if (dark) a1_200 else a1_600
    val onPrimary get() = if (dark) a1_800 else Color.WHITE
    val tonal get() = if (dark) a2_800 else a2_100
    val onTonal get() = if (dark) a2_100 else a2_900
    val outline get() = if (dark) n2_700 else n2_200

    // Roles para la isla (siempre oscura, como en el Pixel)
    val islandAccent get() = a1_200
    val islandOnAccent get() = a1_800
    val islandTonal get() = blend(Color.BLACK, a2_800, 0.85f)
    val islandOnTonal get() = a2_100
    val islandText get() = n1_50
    val islandSubtext get() = n2_200

    companion object {
        fun blend(a: Int, b: Int, t: Float): Int {
            val r = (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt()
            val g = (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt()
            val bl = (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
            return Color.rgb(r, g, bl)
        }

        private val cache = HashMap<String, Typeface>()

        /** Google Sans en los Pixel; en otros teléfonos cae a la fuente del sistema. */
        fun font(medium: Boolean = false, display: Boolean = false): Typeface {
            val name = when {
                display && medium -> "google-sans-medium"
                display -> "google-sans"
                medium -> "google-sans-text-medium"
                else -> "google-sans-text"
            }
            return cache.getOrPut(name) {
                val t = Typeface.create(name, Typeface.NORMAL)
                if (t == Typeface.DEFAULT || t == null) Typeface.create(if (medium) "sans-serif-medium" else "sans-serif", Typeface.NORMAL) else t
            }
        }
    }
}
