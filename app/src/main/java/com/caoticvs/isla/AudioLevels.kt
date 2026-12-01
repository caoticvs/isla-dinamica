package com.caoticvs.isla

import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Niveles de la música que suena (graves → agudos) para mover las ondas a su ritmo (opcional).
 * Usa el Visualizer de Android sobre la salida de audio: no graba ni usa el micrófono, pero
 * Android pide el permiso de "grabar audio" para permitirlo.
 * Todo corre en un hilo propio para no frenar la isla, y si falla no se reintenta enseguida.
 */
object AudioLevels {
    const val BANDS = 5
    val levels = FloatArray(BANDS)
    private val peaks = FloatArray(BANDS) { 1f }
    @Volatile private var lastSound = 0L
    @Volatile private var running = false
    @Volatile private var retryAfter = 0L
    private var viz: Visualizer? = null
    private val thread by lazy { HandlerThread("isla-audio").apply { start() } }
    private val bg by lazy { Handler(thread.looper) }

    /** Estado legible para los ajustes. */
    @Volatile var status = "esperando que suene música"

    /** Rangos de frecuencia (índices de la FFT) de cada barra, de graves a agudos. */
    private val ranges = arrayOf(1..2, 3..5, 6..10, 11..20, 21..40)

    /** Hay sonido real y reciente; si no, las ondas usan su animación normal. */
    fun fresh(): Boolean = running && SystemClock.elapsedRealtime() - lastSound < 600

    /** Pide encender o apagar el analizador; barato de llamar seguido. */
    fun want(on: Boolean) {
        if (on == running) return
        if (on && SystemClock.elapsedRealtime() < retryAfter) return
        running = on
        bg.post { if (on) open() else close("en pausa (sin música en la isla)") }
    }

    private fun open() {
        if (viz != null) return
        try {
            val v = Visualizer(0)
            v.enabled = false
            v.captureSize = Visualizer.getCaptureSizeRange()[0].coerceAtLeast(128)
            v.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(vz: Visualizer?, waveform: ByteArray?, rate: Int) {}
                override fun onFftDataCapture(vz: Visualizer?, fft: ByteArray?, rate: Int) {
                    if (fft != null) process(fft)
                }
            }, Visualizer.getMaxCaptureRate() / 2, false, true)
            v.enabled = true
            viz = v
            status = "conectando…"
        } catch (e: Exception) {
            running = false
            retryAfter = SystemClock.elapsedRealtime() + 60_000   // no insistir: esperar un minuto
            close("Android no permite el analizador (" + (e.message ?: e.javaClass.simpleName) + ")")
        }
    }

    private fun close(newStatus: String) {
        try { viz?.enabled = false } catch (_: Exception) { }
        try { viz?.release() } catch (_: Exception) { }
        viz = null
        levels.fill(0f)
        status = newStatus
    }

    private fun process(fft: ByteArray) {
        val now = SystemClock.elapsedRealtime()
        if (fft.any { it.toInt() != 0 }) {
            lastSound = now
            status = "recibiendo la música ✓"
        } else if (now - lastSound > 2500) {
            status = "el sistema entrega silencio para esta app"
        }
        val bins = fft.size / 2
        for (b in 0 until BANDS) {
            var sum = 0f
            var n = 0
            for (k in ranges[b]) {
                if (k >= bins) break
                val re = fft[2 * k].toFloat()
                val im = fft[2 * k + 1].toFloat()
                sum += sqrt(re * re + im * im)
                n++
            }
            val mag = if (n > 0) sum / n else 0f
            val db = if (mag > 0f) 20f * log10(mag) else 0f
            // Ganancia automática por barra: el pico baja despacio para adaptarse al volumen
            peaks[b] = max(peaks[b] * 0.995f, max(db, 8f))
            val target = ((db - (peaks[b] - 26f)) / 26f).coerceIn(0f, 1f)
            // Sube rápido y baja suave, como un ecualizador real
            levels[b] = if (target > levels[b]) target else levels[b] * 0.82f + target * 0.18f
        }
    }
}
