package com.caoticvs.isla

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper

/** Vigila la linterna y las grabaciones de audio del teléfono para mostrarlas en la isla. */
object SysWatch {
    const val TORCH_KEY = "sys:torch"
    const val REC_KEY = "sys:rec"

    private val h = Handler(Looper.getMainLooper())
    private var cam: CameraManager? = null
    private var audio: AudioManager? = null
    private var prefs: Prefs? = null

    /** Cámara con flash y su nivel máximo de intensidad (1 = sin intensidad regulable). */
    var torchId: String? = null; private set
    var torchMax = 1; private set
    var torchOn = false; private set
    var torchLevel = 1; private set
    private var recSince = 0L

    private val torchCb = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(id: String, enabled: Boolean) {
            if (id != torchId) return
            torchOn = enabled
            if (enabled && Build.VERSION.SDK_INT >= 33) {
                try { torchLevel = cam?.getTorchStrengthLevel(id) ?: torchMax } catch (_: Exception) {}
            }
            publishTorch()
        }
        override fun onTorchStrengthLevelChanged(id: String, newStrengthLevel: Int) {
            if (id != torchId) return
            torchLevel = newStrengthLevel
            publishTorch()
        }
    }

    private val recCb = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) = checkRec(configs)
    }

    fun start(ctx: Context, p: Prefs) {
        prefs = p
        cam = ctx.getSystemService(CameraManager::class.java)
        audio = ctx.getSystemService(AudioManager::class.java)
        try {
            val c = cam!!
            torchId = c.cameraIdList.firstOrNull { id ->
                val ch = c.getCameraCharacteristics(id)
                ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                        ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: c.cameraIdList.firstOrNull { c.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            torchId?.let { id ->
                if (Build.VERSION.SDK_INT >= 33) {
                    torchMax = c.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL) ?: 1
                    torchLevel = torchMax
                }
            }
            c.registerTorchCallback(torchCb, h)
        } catch (_: Exception) { }
        try {
            audio?.registerAudioRecordingCallback(recCb, h)
            checkRec(audio?.activeRecordingConfigurations)
        } catch (_: Exception) { }
    }

    fun stop() {
        try { cam?.unregisterTorchCallback(torchCb) } catch (_: Exception) { }
        try { audio?.unregisterAudioRecordingCallback(recCb) } catch (_: Exception) { }
        IslandBus.removeOngoing(TORCH_KEY); IslandBus.removeOngoing(REC_KEY)
    }

    /** Vuelve a publicar según las opciones (si el usuario las cambia). */
    fun refresh() {
        publishTorch()
        checkRec(try { audio?.activeRecordingConfigurations } catch (_: Exception) { null })
    }

    // ------------------------------------------------------------ linterna

    fun setTorch(on: Boolean) {
        val id = torchId ?: return
        try {
            if (on && Build.VERSION.SDK_INT >= 33 && torchMax > 1) cam?.turnOnTorchWithStrengthLevel(id, torchLevel.coerceIn(1, torchMax))
            else cam?.setTorchMode(id, on)
        } catch (_: Exception) { }
    }

    /** Cambia la intensidad (1..torchMax). */
    fun setTorchLevel(level: Int) {
        val id = torchId ?: return
        if (Build.VERSION.SDK_INT < 33 || torchMax <= 1) return
        torchLevel = level.coerceIn(1, torchMax)
        try { cam?.turnOnTorchWithStrengthLevel(id, torchLevel) } catch (_: Exception) { }
    }

    fun torchPercent(): Int = if (torchMax <= 1) 100 else (torchLevel * 100f / torchMax).toInt().coerceIn(1, 100)

    private fun publishTorch() {
        if (torchOn && prefs?.b(Prefs.F_TORCH) == true) {
            IslandBus.putOngoing(IslandItem(key = TORCH_KEY, type = ItemType.TORCH, pkg = "android",
                appName = "Linterna", level = torchPercent()))
        } else if (IslandBus.ongoing.containsKey(TORCH_KEY)) IslandBus.removeOngoing(TORCH_KEY)
    }

    // ------------------------------------------------------------ grabación

    private fun checkRec(configs: List<AudioRecordingConfiguration>?) {
        // Grabaciones de voz reales: se ignoran llamadas, asistente y la captura interna de pantalla
        val ignored = setOf(
            MediaRecorder.AudioSource.VOICE_CALL, MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.REMOTE_SUBMIX,
            MediaRecorder.AudioSource.VOICE_UPLINK, MediaRecorder.AudioSource.VOICE_DOWNLINK, 1999
        )
        val active = configs.orEmpty().any { c ->
            c.clientAudioSource !in ignored && !(Build.VERSION.SDK_INT >= 29 && c.isClientSilenced)
        }
        val inCall = IslandBus.ongoing.values.any { it.type == ItemType.CALL }
        if (active && !inCall && prefs?.b(Prefs.F_REC) == true) {
            if (recSince == 0L) recSince = System.currentTimeMillis()
            if (!IslandBus.ongoing.containsKey(REC_KEY)) {
                IslandBus.putOngoing(IslandItem(key = REC_KEY, type = ItemType.RECORDING, pkg = "android",
                    appName = "Grabando", showChrono = true, chronoWhen = recSince))
            }
        } else {
            if (!active) recSince = 0L
            if (IslandBus.ongoing.containsKey(REC_KEY)) IslandBus.removeOngoing(REC_KEY)
        }
    }
}
