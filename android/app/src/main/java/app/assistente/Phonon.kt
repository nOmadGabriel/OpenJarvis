package app.assistente

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.io.File

/**
 * Vozes brasileiras no próprio aparelho, com o modelo Phonon 40M, da Gradium.
 * A ligação com a biblioteca segue o PhononTTS.kt de https://github.com/gradium-ai/xn-ptts (MIT ou Apache 2.0).
 */
class Phonon(folder: File) : AutoCloseable {
    private var handle: Pointer?

    init {
        check(supported) { "processador sem as instruções que as vozes brasileiras usam" }
        handle = lib.ptts_new(folder.path, 0, "pt") ?: error("vozes brasileiras não abriram: ${lib.ptts_last_error(null)}")
        try {
            Voice.entries.mapNotNull { it.file }.forEach { ok(lib.ptts_add_voice(open(), it, File(folder, "$it.safetensors").path)) }
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    /** Entrega o som em pedaços enquanto a frase ainda está sendo feita. Para quando [alive] disser que não precisa mais. */
    fun speak(text: String, voice: String, alive: () -> Boolean, onSound: (FloatArray) -> Unit) {
        val words = Supertonic.plain(text)
        if (words.isEmpty()) return
        ok(lib.ptts_set_voice(open(), voice))
        val piece = FloatArray(PIECE)
        var filled = 0
        var thrown: Throwable? = null
        // Fica em uma variável para não ser descartado enquanto a biblioteca o usa.
        val hear = Lib.FrameFn { pcm, n, _ ->
            try {
                for (sample in pcm.getFloatArray(0, n.toInt())) {
                    piece[filled++] = (sample * GAIN).coerceIn(-1f, 1f)
                    if (filled == PIECE) {
                        // Interrompida, a biblioteca ainda entrega o que já tinha pronto.
                        if (!alive()) return@FrameFn false
                        onSound(piece.copyOf())
                        filled = 0
                    }
                }
                alive()
            } catch (e: Throwable) {
                thrown = e
                false
            }
        }
        val done = lib.ptts_speak(open(), words, hear, null, Result())
        thrown?.let { throw it }
        ok(done)
        if (filled > 0 && alive()) onSound(piece.copyOf(filled))
    }

    override fun close() {
        handle?.let { lib.ptts_free(it) }
        handle = null
    }

    private fun open() = checkNotNull(handle) { "vozes brasileiras já fechadas" }

    private fun ok(result: Byte) = check(result.toInt() != 0) { "vozes brasileiras: ${lib.ptts_last_error(handle)}" }

    @Structure.FieldOrder("frames", "samples", "firstMs", "totalMs")
    class Result : Structure() {
        @JvmField var frames: Int = 0
        @JvmField var samples: Long = 0
        @JvmField var firstMs: Double = 0.0
        @JvmField var totalMs: Double = 0.0
    }

    /** ptts.h. O `bool` do C tem um byte. */
    @Suppress("FunctionName")
    private interface Lib : Library {
        fun ptts_new(dir: String, unit: Int, lang: String): Pointer?
        fun ptts_speak(h: Pointer, text: String, cb: FrameFn, user: Pointer?, out: Result): Byte
        fun ptts_set_voice(h: Pointer, name: String): Byte
        fun ptts_add_voice(h: Pointer, name: String, path: String): Byte
        fun ptts_last_error(h: Pointer?): String?
        fun ptts_free(h: Pointer)

        fun interface FrameFn : Callback {
            fun invoke(pcm: Pointer, n: Long, user: Pointer?): Boolean
        }
    }

    companion object {
        const val RATE = 24_000

        /** Meio segundo por vez: começa logo e aguenta uma demora curta. */
        private const val PIECE = RATE / 2

        /** O modelo fala mais baixo que as outras vozes. */
        private const val GAIN = 1.4f

        private val lib: Lib by lazy {
            // Sem isto ele usaria todos os núcleos, e os lentos atrasariam os rápidos. Vale só antes da primeira carga.
            runCatching { android.system.Os.setenv("RAYON_NUM_THREADS", Runtime.getRuntime().availableProcessors().coerceIn(1, 4).toString(), true) }
            // Sem dizer a codificação, os acentos dependeriam da configuração do aparelho.
            Native.load("ptts_ffi", Lib::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
        }

        /** A biblioteca usa instruções comuns desde 2019; em um processador sem elas, o app fecharia sozinho. */
        val supported by lazy {
            val features = runCatching { File("/proc/cpuinfo").readLines() }.getOrDefault(emptyList()).filter { it.startsWith("Features") }
            features.all { line -> line.split(' ').containsAll(listOf("asimddp", "asimdhp")) }
        }
    }
}
