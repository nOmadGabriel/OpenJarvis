package app.assistente

import android.content.Context
import android.os.Handler
import android.os.Looper

/** Mantém as vozes na memória só enquanto há conversa. Uma frase por vez e um pacote por vez. */
object VoiceEngine {
    private const val IDLE_MS = 90_000L
    private val main = Handler(Looper.getMainLooper())
    private val rest = Runnable { Thread(::release, "vozes-descanso").start() }
    private var engine: AutoCloseable? = null

    @Synchronized
    fun load(context: Context, pack: VoicePack): AutoCloseable {
        main.removeCallbacks(rest)
        main.postDelayed(rest, IDLE_MS)
        engine?.let { if ((it is Phonon) == (pack == VoicePack.BRAZIL)) return it }
        release()
        main.postDelayed(rest, IDLE_MS)
        val folder = pack.folder(context)
        return (if (pack == VoicePack.BRAZIL) Phonon(folder) else Supertonic(folder)).also { engine = it }
    }

    /** Entrega o som de [text] em um ou mais pedaços. */
    @Synchronized
    fun speak(context: Context, text: String, voice: Voice, speed: Float, alive: () -> Boolean, onSound: (FloatArray) -> Unit) {
        if (!alive()) return
        when (val engine = load(context, voice.pack)) {
            is Phonon -> engine.speak(text, voice.file!!, alive, onSound)
            is Supertonic -> {
                onSound(engine.speak(text, voice.number, speed, alive))
                onSound(FloatArray(Supertonic.RATE / 5))
            }
        }
    }

    @Synchronized
    fun release() {
        main.removeCallbacks(rest)
        engine?.close()
        engine = null
    }
}
