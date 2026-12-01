package com.caoticvs.isla

import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Lee notificaciones y reproductores de música para alimentar la isla. */
class NotifListener : NotificationListenerService() {

    private lateinit var prefs: Prefs
    private var msm: MediaSessionManager? = null
    private val callbacks = HashMap<MediaController, MediaController.Callback>()
    private var controllers: List<MediaController> = emptyList()
    private val seen = HashMap<String, Long>()

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        bindControllers(list ?: emptyList())
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        prefs = Prefs(this)
        try {
            val m = getSystemService(MediaSessionManager::class.java)
            msm = m
            val cn = ComponentName(this, NotifListener::class.java)
            m.addOnActiveSessionsChangedListener(sessionsListener, cn)
            bindControllers(m.getActiveSessions(cn))
        } catch (_: Exception) { }
        try {
            activeNotifications?.forEach { handle(it, initial = true) }
        } catch (_: Exception) { }
    }

    override fun onListenerDisconnected() {
        instance = null
        try { msm?.removeOnActiveSessionsChangedListener(sessionsListener) } catch (_: Exception) { }
        callbacks.forEach { (c, cb) -> c.unregisterCallback(cb) }
        callbacks.clear()
        super.onListenerDisconnected()
    }

    // ---------------- Música ----------------

    private fun bindControllers(list: List<MediaController>) {
        callbacks.forEach { (c, cb) -> try { c.unregisterCallback(cb) } catch (_: Exception) { } }
        callbacks.clear()
        controllers = list
        for (c in list) {
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = refreshMedia()
                override fun onMetadataChanged(metadata: MediaMetadata?) = refreshMedia()
                override fun onSessionDestroyed() = refreshMedia()
            }
            try { c.registerCallback(cb); callbacks[c] = cb } catch (_: Exception) { }
        }
        refreshMedia()
    }

    private fun refreshMedia() {
        if (!::prefs.isInitialized) prefs = Prefs(this)
        val bl = prefs.blacklist
        val candidates = controllers.filter { it.packageName !in bl && it.metadata != null }
        val c = candidates.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: candidates.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PAUSED }
        if (c == null) { IslandBus.setMedia(null); return }
        val md = c.metadata!!
        val st = c.playbackState
        val art: Bitmap? = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        IslandBus.setMedia(
            MediaInfo(
                controller = c,
                pkg = c.packageName,
                title = title,
                artist = artist,
                art = art,
                playing = st?.state == PlaybackState.STATE_PLAYING,
                duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION),
                position = st?.position ?: 0L,
                positionTime = st?.lastPositionUpdateTime ?: SystemClock.elapsedRealtime(),
                speed = if ((st?.playbackSpeed ?: 0f) > 0f) st!!.playbackSpeed else 1f,
                explicit = md.getLong("android.media.IS_EXPLICIT") == 1L
            )
        )
    }

    // ---------------- Notificaciones ----------------

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try { handle(sbn, initial = false) } catch (_: Exception) { }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        IslandBus.removeOngoing(sbn.key)
    }

    private fun appLabel(pkg: String): String = try {
        val pm = packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) { pkg }

    /** Claves de las notificaciones que existen ahora mismo en el sistema. */
    fun activeKeys(): Set<String>? = try { activeNotifications?.map { it.key }?.toHashSet() } catch (_: Exception) { null }

    companion object {
        var instance: NotifListener? = null

        /** Resumen técnico de las notificaciones en curso, para diagnosticar apps que no se ven bien. */
        fun dump(): String {
            val l = instance ?: return "El acceso a notificaciones no está activo."
            val sb = StringBuilder()
            val list = try { l.activeNotifications } catch (_: Exception) { null } ?: return "Sin datos."
            list.filter { it.notification.flags and Notification.FLAG_ONGOING_EVENT != 0 }.forEach { sbn ->
                val n = sbn.notification
                sb.append("■ ").append(sbn.packageName).append("\n")
                sb.append("  category=").append(n.category).append("  channel=").append(n.channelId)
                    .append("  flags=0x").append(Integer.toHexString(n.flags)).append("\n")
                for (k in n.extras.keySet().sorted()) {
                    if (k.contains("icon", true) || k.contains("picture", true) || k.contains("bitmap", true)) continue
                    @Suppress("DEPRECATION")
                    val v = n.extras.get(k)
                    var vs = when (v) {
                        is Array<*> -> v.joinToString(", ", "[", "]")
                        is IntArray -> v.joinToString(", ", "[", "]")
                        else -> v.toString()
                    }
                    if (vs.length > 80) vs = vs.take(80) + "…"
                    sb.append("  ").append(k).append(" = ").append(vs).append("\n")
                }
                sb.append("  when=").append(n.`when`).append("\n\n")
            }
            return if (sb.isEmpty()) "No hay notificaciones en curso ahora mismo." else sb.toString()
        }
    }

    /** Abre la vista personalizada de la notificación y busca un cronómetro o un texto con la hora. */
    private fun readCustomTime(n: Notification, pkg: String = ""): Triple<Long?, Boolean, String>? {
        @Suppress("DEPRECATION")
        val views = listOfNotNull(n.contentView, n.bigContentView).ifEmpty {
            // Sin vista propia: usamos la que arma el sistema con la plantilla de la notificación
            try {
                val b = Notification.Builder.recoverBuilder(createPackageContext(pkg.ifEmpty { packageName }, CONTEXT_RESTRICTED), n)
                listOfNotNull(b.createContentView(), b.createBigContentView())
            } catch (_: Exception) { emptyList() }
        }
        for (rv in views) {
            try {
                val root = rv.apply(this, android.widget.FrameLayout(this))
                var found: Triple<Long?, Boolean, String>? = null
                fun walk(v: android.view.View) {
                    if (found != null) return
                    if (v is android.widget.Chronometer) {
                        val whenMs = v.base - android.os.SystemClock.elapsedRealtime() + System.currentTimeMillis()
                        found = Triple(whenMs, Build.VERSION.SDK_INT >= 24 && v.isCountDown, "")
                        return
                    }
                    if (v is android.widget.TextView) {
                        val m = Regex("""^\s*-?\d{1,2}(:\d{2}){1,2}(\.\d+)?\s*$""").find(v.text?.toString() ?: "")
                        if (m != null) { found = Triple(null, false, m.value.trim()); return }
                    }
                    if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
                }
                walk(root)
                if (found != null) return found
            } catch (_: Exception) { }
        }
        return null
    }

    private fun n0(sbn: StatusBarNotification): String = sbn.notification.channelId ?: ""

    private fun handle(sbn: StatusBarNotification, initial: Boolean) {
        if (!::prefs.isInitialized) prefs = Prefs(this)
        val pkg = sbn.packageName
        if ((pkg == packageName && n0(sbn) != "prueba") || pkg in prefs.blacklist) return
        val n = sbn.notification
        val ex = n.extras
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        // La grabación de pantalla ya tiene su propio chip rojo del sistema: no va a la isla
        if (pkg == "com.android.systemui" && n.flags and Notification.FLAG_ONGOING_EVENT != 0) {
            IslandBus.removeOngoing(sbn.key)
            return
        }
        // La música va por el reproductor, no por la notificación
        if (ex.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
            try { n.smallIcon?.loadDrawable(createPackageContext(pkg, 0))?.let { IslandBus.mediaIcons[pkg] = it } } catch (_: Exception) { }
            return
        }

        val title = (ex.getCharSequence(Notification.EXTRA_TITLE)
            ?: ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: "").toString()
        var text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_TEXT) ?: "").toString()
        if (text.isEmpty()) {
            val lines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (lines != null && lines.isNotEmpty()) text = lines.last().toString()
        }

        val small = try { n.smallIcon?.loadDrawable(createPackageContext(pkg, 0)) } catch (_: Exception) { null }
        val appIcon = try { packageManager.getApplicationIcon(pkg) } catch (_: Exception) { null }
        val large = try { n.getLargeIcon()?.loadDrawable(this) } catch (_: Exception) { null }
        val actions = n.actions?.toList() ?: emptyList()
        val reply = actions.firstOrNull { a ->
            a.remoteInputs?.any { it.allowFreeFormInput } == true
        }
        val ongoing = n.flags and Notification.FLAG_ONGOING_EVENT != 0
        val template = ex.getString(Notification.EXTRA_TEMPLATE) ?: ""

        val isCall = n.category == Notification.CATEGORY_CALL || template.contains("CallStyle")
        val chrono = ex.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
        val pMax = ex.getInt(Notification.EXTRA_PROGRESS_MAX, 0)
        val pIndeterminate = ex.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)

        val base = IslandItem(
            key = sbn.key, type = ItemType.NOTIFICATION, pkg = pkg, appName = appLabel(pkg),
            icon = appIcon ?: small, largeIcon = large, title = title, text = text,
            contentIntent = n.contentIntent, actions = actions,
            replyAction = if (prefs.b(Prefs.F_REPLY)) reply else null
        )

        // Actualizaciones en vivo de Android 16+ (Uber, Maps, entregas, reloj…)
        val promoted = ex.getBoolean("android.requestPromotedOngoing") ||
                template.contains("ProgressStyle") || ex.containsKey("android.shortCriticalText")
        val clockApp = pkg.contains("deskclock") || pkg.contains(".clock")
        val stopwatchCat = n.category == "stopwatch" || n.category == "progress" && clockApp
        var badge = (ex.getCharSequence("android.shortCriticalText") ?: "").toString()
        if (badge.isEmpty() && clockApp && !chrono) {
            // El reloj a veces pone el tiempo restante como texto
            val m = Regex("""\d{1,2}(:\d{2}){1,2}""").find(title + " " + text)
            if (m != null) badge = m.value
        }
        var cd = Build.VERSION.SDK_INT >= 24 && ex.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)
        var chronoOn = chrono
        var whenMs = n.`when`
        if (!chrono && clockApp && ongoing) {
            // El Reloj dibuja su tiempo en una vista propia: la abrimos y leemos su cronómetro
            readCustomTime(n, pkg)?.let { t ->
                if (t.first != null) { chronoOn = true; whenMs = t.first!!; cd = t.second }
                else if (t.third.isNotEmpty() && badge.isEmpty()) badge = t.third
            }
            // Si no hay cronómetro visible pero la hora de la notificación está en el futuro,
            // es la hora en que termina el temporizador: cuenta regresiva hasta ahí
            if (!chronoOn && n.`when` > System.currentTimeMillis() + 1500) {
                chronoOn = true; whenMs = n.`when`; cd = true
            }
        }

        // Si dejó de estar en curso o la descarga llegó al 100 %, sale de la isla
        val finished = pMax > 0 && !pIndeterminate && ex.getInt(Notification.EXTRA_PROGRESS, 0) >= pMax
        if ((!ongoing || finished) && IslandBus.ongoing.containsKey(sbn.key)) IslandBus.removeOngoing(sbn.key)
        if (finished && !isCall && !chrono) return

        when {
            isCall && prefs.b(Prefs.F_CALL) -> {
                val incoming = !chrono
                IslandBus.putOngoing(
                    base.copy(
                        type = ItemType.CALL, showChrono = chrono, chronoWhen = n.`when`,
                        incoming = incoming
                    )
                )
            }
            isCall -> return
            (chrono || stopwatchCat || clockApp && badge.isNotEmpty()) && ongoing && clockApp && prefs.b(Prefs.F_TIMER) -> {
                IslandBus.putOngoing(
                    base.copy(type = ItemType.TIMER, showChrono = chronoOn, chronoWhen = whenMs, countDown = cd, badge = badge,
                        notification = n, color = n.color)
                )
            }
            promoted && ongoing && prefs.b(Prefs.F_LIVE) -> {
                IslandBus.putOngoing(
                    base.copy(
                        type = ItemType.LIVE, showChrono = chrono, chronoWhen = n.`when`, countDown = cd,
                        badge = badge,
                        progress = if (pMax > 0) ex.getInt(Notification.EXTRA_PROGRESS, 0) else -1,
                        progressMax = pMax,
                        color = n.color,
                        notification = n
                    )
                )
            }
            chrono && ongoing && prefs.b(Prefs.F_TIMER) -> {
                IslandBus.putOngoing(
                    base.copy(type = ItemType.TIMER, showChrono = true, chronoWhen = n.`when`, countDown = cd)
                )
            }
            ongoing && (pMax > 0 || pIndeterminate) && prefs.b(Prefs.F_PROGRESS) -> {
                IslandBus.putOngoing(
                    base.copy(
                        type = ItemType.PROGRESS,
                        progress = if (pIndeterminate) -1 else ex.getInt(Notification.EXTRA_PROGRESS, 0),
                        progressMax = pMax
                    )
                )
            }
            ongoing -> return
            initial -> return
            prefs.b(Prefs.F_NOTIF) -> {
                // Evitar repetir avisos silenciosos o actualizaciones
                val ranking = NotificationListenerService.Ranking()
                if (currentRanking?.getRanking(sbn.key, ranking) == true &&
                    ranking.importance < NotificationManager.IMPORTANCE_DEFAULT) return
                if (title.isEmpty() && text.isEmpty()) return
                val now = System.currentTimeMillis()
                val sig = sbn.key + "|" + title + "|" + text
                val last = seen[sig]
                if (last != null && now - last < 30_000) return
                if (n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0 && seen.keys.any { it.startsWith(sbn.key + "|") } && last != null) return
                seen[sig] = now
                if (seen.size > 200) seen.entries.removeAll { now - it.value > 120_000 }
                IslandBus.pushTransient(base)
            }
        }
    }
}
