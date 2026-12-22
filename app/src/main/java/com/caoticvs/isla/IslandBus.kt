package com.caoticvs.isla

import android.app.Notification
import android.app.PendingIntent
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper

enum class ItemType { CALL, LIVE, TIMER, MEDIA, CHARGING, LOWBAT, NOTIFICATION, PROGRESS, TORCH, RECORDING, NAV }

/** Una "actividad" que la isla puede mostrar. */
data class IslandItem(
    val key: String,
    val type: ItemType,
    val pkg: String,
    val appName: String = "",
    val icon: Drawable? = null,
    val largeIcon: Drawable? = null,
    val title: String = "",
    val text: String = "",
    val showChrono: Boolean = false,
    val chronoWhen: Long = 0L,
    val countDown: Boolean = false,
    val contentIntent: PendingIntent? = null,
    val actions: List<Notification.Action> = emptyList(),
    val replyAction: Notification.Action? = null,
    val progress: Int = -1,
    val progressMax: Int = 0,
    val incoming: Boolean = false,
    val level: Int = 0,
    /** Texto corto de las actualizaciones en vivo ("5 min", "Llegando"). */
    val badge: String = "",
    /** Color que la app pidió para la notificación (0 = ninguno). */
    val color: Int = 0,
    /** Notificación original, para dibujar la misma vista del sistema. */
    val notification: Notification? = null,
    /** Temporizador o cronómetro en pausa: tiempo que muestra (ms); -1 si está corriendo. */
    val pausedMs: Long = -1L,
    /** Texto secundario (navegación: "6 min · 4.9 km · Llegada 12:12"). */
    val subText: String = "",
    /** Código de verificación detectado en el mensaje (para copiarlo con un toque). */
    val otpCode: String = "",
)

data class MediaInfo(
    val controller: MediaController,
    val pkg: String,
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val playing: Boolean,
    val duration: Long,
    val position: Long,
    val positionTime: Long,
    val speed: Float,
    val explicit: Boolean = false,
    /** Sitio que suena en un navegador ("youtube.com"), si aplica. */
    val origin: String? = null
) {
    /** Posición estimada en este instante. */
    fun livePosition(): Long {
        if (!playing) return position
        val p = position + ((android.os.SystemClock.elapsedRealtime() - positionTime) * speed).toLong()
        return if (duration > 0) p.coerceIn(0, duration) else p.coerceAtLeast(0)
    }
}

/** Centro de comunicación entre los servicios y la isla. */
object IslandBus {
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<() -> Unit>()

    /** Actividades persistentes (llamada, cronómetro, descarga). */
    val ongoing = LinkedHashMap<String, IslandItem>()
    /** Avisos de paso (notificaciones, carga, batería baja). */
    val transient = ArrayDeque<IslandItem>()
    /** Notificaciones recientes que se pueden ver y responder desde el carrusel. */
    val recent = LinkedHashMap<String, IslandItem>()
    var media: MediaInfo? = null
    /** Estado del cargador y nivel de batería (0-100). */
    @Volatile var charging = false
    @Volatile var batteryLevel = 0
    /** Ícono pequeño (monocromo) de la notificación de música de cada app. */
    val mediaIcons = HashMap<String, Drawable>()
    /** Sitio que está sonando en cada navegador (por paquete del navegador). */
    val mediaOrigins = HashMap<String, String>()

    fun listen(l: () -> Unit) { listeners.add(l) }
    fun unlisten(l: () -> Unit) { listeners.remove(l) }

    fun changed() {
        main.post { listeners.toList().forEach { it() } }
    }

    fun putOngoing(item: IslandItem) = main.post {
        ongoing[item.key] = item; listeners.toList().forEach { it() }
    }

    fun removeOngoing(key: String) = main.post {
        val a = ongoing.remove(key) != null
        val b = recent.remove(key) != null
        if (a || b) listeners.toList().forEach { it() }
        if (transient.removeAll { it.key == key }) listeners.toList().forEach { it() }
    }

    fun pushTransient(item: IslandItem) = main.post {
        transient.removeAll { it.key == item.key }
        transient.addLast(item)
        while (transient.size > 6) transient.removeFirst()
        listeners.toList().forEach { it() }
    }

    fun setMedia(m: MediaInfo?) = main.post {
        media = m; listeners.toList().forEach { it() }
    }
}
