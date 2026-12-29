package app.assistente

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Random

/**
 * Transforma texto em fala no próprio aparelho, com o modelo Supertonic 3, da Supertone.
 * O texto vira som em quatro redes: duração, leitura, desenho da fala (em passos) e vocalização.
 */
class Supertonic(folder: File) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        setInterOpNumThreads(1)
    }
    private val sessions = mutableListOf<OrtSession>()
    private val duration: OrtSession
    private val encoder: OrtSession
    private val estimator: OrtSession
    private val vocoder: OrtSession
    private val index = numbers(File(folder, "unicode_indexer.bin")).asIntBuffer().let { b -> IntArray(b.remaining()).also(b::get) }
    private val styles: FloatArray
    private val timing: FloatArray
    private val random = Random()

    /** Passos do desenho da fala: menos passos são mais rápidos e um pouco menos limpos. */
    private var steps = STEPS

    init {
        val voices = numbers(File(folder, "voice.bin")).apply { position(6 * Long.SIZE_BYTES) }.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        styles = FloatArray(VOICES * STYLE).also(voices::get)
        timing = FloatArray(VOICES * TIMING).also(voices::get)
        try {
            fun open(name: String) = env.createSession(File(folder, "$name.int8.onnx").path, options).also(sessions::add)
            duration = open("duration_predictor")
            encoder = open("text_encoder")
            estimator = open("vector_estimator")
            vocoder = open("vocoder")
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun numbers(file: File) = ByteBuffer.wrap(file.readBytes()).order(ByteOrder.LITTLE_ENDIAN)

    /** Som de uma frase, em [RATE] amostras por segundo. Volta vazio se [alive] disser que não precisa mais. */
    fun speak(text: String, voice: Int, speed: Float, alive: () -> Boolean = { true }): FloatArray {
        val ids = clean(text).map { index.getOrElse(it.code) { -1 }.toLong() }.filter { it >= 0 }.toLongArray()
        if (ids.isEmpty()) return FloatArray(0)
        val began = System.nanoTime()
        val length = ids.size.toLong()
        val open = mutableListOf<AutoCloseable>()
        fun floats(data: FloatArray, vararg shape: Long) =
            OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape).also(open::add)
        try {
            val letters = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, length)).also(open::add)
            val mask = floats(FloatArray(ids.size) { 1f }, 1, 1, length)
            val style = floats(styles.copyOfRange(voice * STYLE, (voice + 1) * STYLE), 1, 50, 256)
            val pace = floats(timing.copyOfRange(voice * TIMING, (voice + 1) * TIMING), 1, 8, 16)
            val seconds = duration.run(mapOf("text_ids" to letters, "style_dp" to pace, "text_mask" to mask)).use { read(it)[0] } / speed
            check(seconds.isFinite() && seconds > 0 && seconds < MAX_SECONDS) { "duração inválida: $seconds" }
            val samples = (seconds * RATE).toInt()
            val frames = (samples + FRAME - 1) / FRAME
            val read = encoder.run(mapOf("text_ids" to letters, "style_ttl" to style, "text_mask" to mask)).also(open::add)[0] as OnnxTensor
            val whole = floats(FloatArray(frames) { 1f }, 1, 1, frames.toLong())
            val total = floats(floatArrayOf(steps.toFloat()), 1)
            var drawing = FloatArray(CHANNELS * frames) { random.nextGaussian().toFloat() }
            for (step in 0 until steps) {
                if (!alive()) return FloatArray(0)
                val at = floats(floatArrayOf(step.toFloat()), 1)
                val noisy = floats(drawing, 1, CHANNELS.toLong(), frames.toLong())
                drawing = estimator.run(
                    mapOf(
                        "noisy_latent" to noisy, "text_emb" to read, "style_ttl" to style, "latent_mask" to whole,
                        "text_mask" to mask, "current_step" to at, "total_step" to total,
                    ),
                ).use(::read)
            }
            val sound = vocoder.run(mapOf("latent" to floats(drawing, 1, CHANNELS.toLong(), frames.toLong()))).use(::read)
            // Em um aparelho mais lento, a frase seguinte precisa ficar pronta antes de esta acabar.
            if ((System.nanoTime() - began) / 1e9f > seconds * SLOW) steps = FEWER_STEPS
            return FloatArray(minOf(samples, sound.size)) { (sound[it] * GAIN).coerceIn(-1f, 1f) }
        } finally {
            open.asReversed().forEach(AutoCloseable::close)
        }
    }

    private fun read(result: OrtSession.Result): FloatArray {
        val out = (result[0] as OnnxTensor).floatBuffer
        return FloatArray(out.remaining()).also { out.get(it) }
    }

    override fun close() {
        sessions.forEach(OrtSession::close)
        options.close()
    }

    companion object {
        const val RATE = 44_100
        const val VOICES = 10
        private const val FRAME = 3072
        private const val CHANNELS = 144
        private const val STYLE = 50 * 256
        private const val TIMING = 8 * 16
        private const val STEPS = 8
        private const val FEWER_STEPS = 5
        private const val SLOW = 0.7f
        /** O modelo fala baixo perto da voz do celular. */
        private const val GAIN = 1.8f
        private const val MAX_SECONDS = 60f
        private const val FIRST = 60
        private const val LONG = 160

        /** Deixa só o que o modelo conhece: letras separadas dos acentos, sem símbolos, com ponto no fim. */
        fun clean(text: String): String {
            val plain = plain(text)
            return if (plain.isEmpty()) "" else "<pt>" + Normalizer.normalize(plain, Normalizer.Form.NFKD) + "</pt>"
        }

        /** O texto só com palavras e pontuação, terminado em ponto. */
        fun plain(text: String): String {
            val plain = Numbers.spell(text)
                .replace(Regex("[–—‑]"), "-").replace(Regex("[“”]"), "\"").replace(Regex("[‘’´`]"), "'")
                .replace("&", " e ").replace(Regex("[_\\[\\]|/#*<>{}\\\\=+~^]"), " ")
                .replace(Regex("\\s+([,.!?;:])"), "$1").replace(Regex("\\s+"), " ").trim()
            if (plain.none(Char::isLetterOrDigit)) return ""
            return if (plain.last() in ".!?;:,'\")") plain else "$plain."
        }

        /** Divide em frases. A primeira é curta, para a voz começar logo. */
        fun phrases(text: String, first: Boolean = true): List<String> =
            sentences(text).flatMapIndexed { i, sentence -> cut(sentence, if (first && i == 0) FIRST else LONG) }

        fun sentences(text: String): List<String> =
            text.split(Regex("(?<=[.!?…])\\s+(?=[^a-zà-ú])|\\n+")).map(String::trim).filter { it.any(Char::isLetterOrDigit) }

        private fun cut(sentence: String, limit: Int): List<String> {
            if (sentence.length <= limit) return listOf(sentence)
            val commas = Regex("[,;:] ").findAll(sentence).map { it.range.last }.filter { it in 15..sentence.length - 15 }.toList()
            val at = commas.lastOrNull { it <= limit } ?: commas.firstOrNull()?.takeIf { it <= LONG }
                ?: sentence.lastIndexOf(' ', LONG).takeIf { sentence.length > 2 * LONG && it > 0 } ?: return listOf(sentence)
            return listOf(sentence.substring(0, at).trim()) + cut(sentence.substring(at).trim(), LONG)
        }
    }
}
