package app.assistente

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer

/**
 * Detecta o chamado no próprio aparelho, com os modelos do openWakeWord: "Hey Jarvis" ou, com [name], o nome ensinado.
 * Cada bloco de 80 ms passa por três redes: espectrograma, representação da fala e classificador.
 */
class WakeWordDetector(
    melModel: ByteArray, embeddingModel: ByteArray, wakeModel: ByteArray?, private val name: NameModel? = null,
) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(1)
        setInterOpNumThreads(1)
    }
    private val mel = env.createSession(melModel, options)
    private val embedding = env.createSession(embeddingModel, options)
    private val wake = wakeModel?.let { env.createSession(it, options) }

    private val audio = FloatArray(OVERLAP + CHUNK)
    private val melFrames = FloatArray(MEL_FRAMES * MEL_BINS)
    private val embeddings = FloatArray(EMBEDDINGS * EMBEDDING_SIZE)
    private var heard = 0

    init {
        reset()
    }

    /** Esquece o áudio anterior, para que a mesma frase não ative duas vezes. */
    fun reset() {
        audio.fill(0f)
        melFrames.fill(1f)
        embeddings.fill(0f)
        heard = 0
    }

    /** Recebe [CHUNK] amostras (16 kHz, mono) e devolve a confiança, de 0 a 1. */
    fun process(chunk: ShortArray): Float {
        hear(chunk)
        if (name != null) return if (heard < WARM) 0f else name.confidence(recent(NameSchool.FRAMES))
        return run(checkNotNull(wake), embeddings, longArrayOf(1, EMBEDDINGS.toLong(), EMBEDDING_SIZE.toLong()))[0]
    }

    /** Os últimos [count] resumos do som ouvido, do mais antigo ao mais novo. */
    fun recent(count: Int): FloatArray = embeddings.copyOfRange(embeddings.size - count * EMBEDDING_SIZE, embeddings.size)

    /** Só ouve, sem dar nota. */
    fun hear(chunk: ShortArray) {
        require(chunk.size == CHUNK) { "Esperado $CHUNK amostras, recebido ${chunk.size}" }
        audio.copyInto(audio, 0, CHUNK, audio.size)
        for (i in chunk.indices) audio[OVERLAP + i] = chunk[i].toFloat()

        val newMel = run(mel, audio, longArrayOf(1, audio.size.toLong()))
        for (i in newMel.indices) newMel[i] = newMel[i] / 10f + 2f
        push(melFrames, newMel)
        push(embeddings, run(embedding, melFrames, longArrayOf(1, MEL_FRAMES.toLong(), MEL_BINS.toLong(), 1)))
        heard++
    }

    private fun push(buffer: FloatArray, new: FloatArray) {
        buffer.copyInto(buffer, 0, new.size, buffer.size)
        new.copyInto(buffer, buffer.size - new.size)
    }

    private fun run(session: OrtSession, input: FloatArray, shape: LongArray): FloatArray =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                val out = (result[0] as OnnxTensor).floatBuffer
                FloatArray(out.remaining()).also { out.get(it) }
            }
        }

    override fun close() {
        mel.close()
        embedding.close()
        wake?.close()
        options.close()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK = 1_280
        private const val OVERLAP = 480
        private const val MEL_FRAMES = 76
        private const val MEL_BINS = 32
        private const val EMBEDDINGS = 16
        const val EMBEDDING_SIZE = 96

        /** Blocos até a memória só ter som de verdade. */
        const val WARM = 15
    }
}
