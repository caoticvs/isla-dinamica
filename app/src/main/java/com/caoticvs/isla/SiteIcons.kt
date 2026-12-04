package com.caoticvs.isla

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Ícono del sitio que suena en el navegador (YouTube, SoundCloud…):
 * primero la app instalada de ese sitio; si no existe, el favicon descargado y guardado.
 */
object SiteIcons {

    /** Paquetes de navegadores conocidos. */
    private val BROWSERS = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
        "com.brave.browser", "com.brave.browser_beta", "org.mozilla.firefox", "org.mozilla.firefox_beta",
        "org.mozilla.focus", "com.microsoft.emmx", "com.opera.browser", "com.opera.mini.native",
        "com.opera.gx", "com.sec.android.app.sbrowser", "com.vivaldi.browser", "com.duckduckgo.mobile.android",
        "com.kiwibrowser.browser", "com.mi.globalbrowser", "com.UCMobile.intl"
    )

    /** Sitio → app nativa de ese sitio. */
    private val APPS = mapOf(
        "music.youtube.com" to "com.google.android.apps.youtube.music",
        "youtube.com" to "com.google.android.youtube",
        "youtu.be" to "com.google.android.youtube",
        "spotify.com" to "com.spotify.music",
        "soundcloud.com" to "com.soundcloud.android",
        "netflix.com" to "com.netflix.mediaclient",
        "twitch.tv" to "tv.twitch.android.app",
        "primevideo.com" to "com.amazon.avod.thirdpartyclient",
        "disneyplus.com" to "com.disney.disneyplus",
        "max.com" to "com.wbd.stream",
        "tiktok.com" to "com.zhiliaoapp.musically",
        "facebook.com" to "com.facebook.katana",
        "instagram.com" to "com.instagram.android",
        "x.com" to "com.twitter.android",
        "twitter.com" to "com.twitter.android",
        "deezer.com" to "deezer.android.app",
        "vimeo.com" to "com.vimeo.android.videoapp",
        "kick.com" to "com.kick.mobile",
        "apple.com" to "com.apple.android.music"
    )

    private val memory = HashMap<String, Drawable>()

    /** Suelta los íconos en memoria; se vuelven a leer del disco cuando hagan falta. */
    fun trimMemory() { memory.clear() }
    /** Estado de cada ícono, para el diagnóstico. */
    val status = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val loading = HashSet<String>()
    private val pool = Executors.newSingleThreadExecutor()

    fun isBrowser(pkg: String): Boolean =
        pkg in BROWSERS || pkg.contains("browser", true) || pkg.contains("chrome", true) || pkg.contains("firefox", true)

    private val DOMAIN = Regex("""(?i)\b((?:[a-z0-9-]+\.)+[a-z]{2,})\b""")

    /** Saca el dominio de un texto como "youtube.com" o "m.youtube.com · Canal". */
    fun domainIn(text: CharSequence?): String? {
        val m = DOMAIN.find(text ?: return null) ?: return null
        return m.value.lowercase().removePrefix("www.").removePrefix("m.")
    }

    /**
     * Ícono para el sitio: app instalada → favicon guardado → null (y lo descarga en segundo plano;
     * al terminar avisa con [onReady]).
     */
    fun get(ctx: Context, domain: String, onReady: () -> Unit): Drawable? {
        memory[domain]?.let { return it }
        // 1) App nativa instalada
        val pkg = APPS[domain] ?: APPS.entries.firstOrNull { domain.endsWith("." + it.key) }?.value
        if (pkg != null) {
            try {
                val d = ctx.packageManager.getApplicationIcon(pkg)
                memory[domain] = d
                status[domain] = "ícono de la app instalada ✓"
                return d
            } catch (_: Exception) { }
        }
        // 2) Favicon guardado en el teléfono
        val file = File(File(ctx.filesDir, "favicons").apply { mkdirs() }, "$domain.png")
        if (file.exists()) {
            BitmapFactory.decodeFile(file.path)?.let {
                val d = BitmapDrawable(ctx.resources, it)
                memory[domain] = d
                status[domain] = "guardado en el teléfono ✓"
                return d
            }
        }
        // 3) Descargarlo una sola vez
        synchronized(loading) { if (!loading.add(domain)) return null }
        status[domain] = "descargando…"
        pool.execute {
            // Varias fuentes, por si alguna falla
            val sources = listOf(
                "https://www.google.com/s2/favicons?domain=$domain&sz=128",
                "https://icons.duckduckgo.com/ip3/$domain.ico",
                "https://$domain/apple-touch-icon.png",
                "https://$domain/favicon.ico"
            )
            var errors = ""
            for (src in sources) {
                try {
                    val c = URL(src).openConnection() as HttpURLConnection
                    c.connectTimeout = 5000; c.readTimeout = 5000
                    c.instanceFollowRedirects = true
                    c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) IslaDinamica")
                    val bmp: Bitmap? = c.inputStream.use { BitmapFactory.decodeStream(it) }
                    c.disconnect()
                    if (bmp != null && bmp.width >= 16) {
                        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        status[domain] = "descargado ✓"
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            memory[domain] = BitmapDrawable(ctx.resources, bmp)
                            onReady()
                        }
                        break
                    }
                    errors += " · sin imagen"
                } catch (e: Exception) {
                    errors += " · " + (e.javaClass.simpleName)
                }
            }
            if (status[domain] == "descargando…") status[domain] = "no se pudo descargar$errors"
            synchronized(loading) { loading.remove(domain) }
        }
        return null
    }
}
