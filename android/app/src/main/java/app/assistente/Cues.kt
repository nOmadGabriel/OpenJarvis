package app.assistente

import android.content.Context
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Os avisos de que ele começou e parou de ouvir. */
class Cues(private val context: Context, private val prefs: Prefs) {
    private val open by lazy { track(chime(listOf(660.0, 988.0), 75, 0.64)) }
    private val close by lazy { track(chime(listOf(494.0), 110, 0.36)) }

    /** Toca as duas notas e diz quanto esperar para elas não entrarem no microfone. */
    fun opening(): Long {
        if (!prefs.cueSound) return 0
        play { open }
        return OPEN_MS
    }

    fun closing() {
        if (prefs.cueSound) play { close }
    }

    /** O microfone acabou de ficar pronto. */
    fun ready() {
        if (!prefs.cueVibrate) return
        runCatching {
            val motor = context.getSystemService(VibratorManager::class.java).defaultVibrator
            val pulse = VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE)
            // Este uso também vibra no silencioso.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                motor.vibrate(pulse, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                motor.vibrate(pulse)
            }
        }.onFailure { Diary.problem("Vibração falhou", it) }
    }

    private fun play(which: () -> AudioTrack) {
        runCatching {
            val track = which()
            if (track.playState != AudioTrack.PLAYSTATE_STOPPED) track.stop()
            track.reloadStaticData()
            track.play()
        }.onFailure { Diary.problem("Toque falhou", it) }
    }

    private fun track(sound: ShortArray): AudioTrack {
        val format = AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        return AudioTrack.Builder().setAudioAttributes(Speaker.ATTRIBUTES).setAudioFormat(format)
            .setBufferSizeInBytes(sound.size * 2).setTransferMode(AudioTrack.MODE_STATIC).build()
            .also { it.write(sound, 0, sound.size) }
    }

    fun release() {
        // Criar só para soltar é barato e evita guardar se já foram usados.
        runCatching { open.release() }
        runCatching { close.release() }
    }

    companion object {
        private const val RATE = 44_100
        private const val OPEN_MS = 170L

        /** Notas em sequência, com entrada e saída suaves para não estalar. */
        fun chime(notes: List<Double>, noteMs: Int, loud: Double): ShortArray {
            val size = RATE * noteMs / 1000
            val edge = RATE * 8 / 1000
            return ShortArray(size * notes.size) { i ->
                val at = i % size
                val turn = 2 * PI * notes[i / size] * at / RATE
                val shape = min(1.0, min(at, size - 1 - at) / edge.toDouble())
                ((sin(turn) * 0.8 + sin(2 * turn) * 0.2) * shape * loud * Short.MAX_VALUE).toInt().toShort()
            }
        }
    }
}
