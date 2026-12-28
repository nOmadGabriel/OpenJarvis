package app.assistente

import android.content.Context
import android.os.Handler
import android.os.Looper

/** Mantém as vozes na memória só enquanto há conversa. Uma frase por vez. */
object VoiceEngine {
    private const val IDLE_MS = 90_000L
    private val main = Handler(Looper.getMainLooper())
    private val rest = Runnable { Thread(::release, "vozes-descanso").start() }
    private var engine: Supertonic? = null

    @Synchronized
    fun load(context: Context): Supertonic {
        main.removeCallbacks(rest)
        main.postDelayed(rest, IDLE_MS)
        return engine ?: Supertonic(VoicePack.folder(context)).also { engine = it }
    }

    @Synchronized
    fun speak(context: Context, text: String, voice: Voice, speed: Float, alive: () -> Boolean): FloatArray =
        if (alive()) load(context).speak(text, voice.number, speed, alive) else FloatArray(0)

    @Synchronized
    fun release() {
        main.removeCallbacks(rest)
        engine?.close()
        engine = null
    }
}
