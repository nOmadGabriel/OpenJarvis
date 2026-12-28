package app.assistente

import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.sqrt

/** Reconhece o nome na voz de quem o ensinou. Guarda só pesos, nenhum áudio. */
class NameModel(val weights: FloatArray, val bias: Float, val base: Float) {
    /** Semelhança com as gravações: perto de 1 quando é o nome, perto de 0 em outra fala. */
    fun likeness(window: FloatArray): Float {
        var sum = bias
        for (i in weights.indices) sum += weights[i] * window[i]
        return sum
    }

    /** Mesma escala do detector pronto: 0,5 é o corte recomendado. */
    fun confidence(window: FloatArray) = (0.5f + likeness(window) - base).coerceIn(0f, 1f)

    fun save(file: File) = DataOutputStream(file.outputStream().buffered()).use { out ->
        out.writeInt(weights.size)
        (weights + bias + base).forEach(out::writeFloat)
    }

    companion object {
        fun file(context: Context) = File(context.noBackupFilesDir, "chamado.bin")

        fun load(file: File): NameModel? = runCatching {
            DataInputStream(file.inputStream().buffered()).use { source ->
                val size = source.readInt()
                check(size == NameSchool.WINDOW) { "tamanho inesperado: $size" }
                NameModel(FloatArray(size) { source.readFloat() }, source.readFloat(), source.readFloat())
            }
        }.getOrNull()
    }
}

/** Uma gravação do nome: o som, com o que veio antes e depois, e onde a palavra começa e termina. */
class Take(val audio: ShortArray, val start: Int, val end: Int)

/** Separa cada repetição do nome do silêncio em volta. */
class TakeCutter {
    private var audio = ShortArray(0)
    private val levels = mutableListOf<Float>()
    private var start = -1
    private var loud = 0
    private var quiet = 0
    private var last = 0

    enum class Problem { SHORT, LONG }

    /** O que há de errado com a última fala recusada. */
    var problem: Problem? = null
        private set

    fun feed(frame: ShortArray): Take? {
        audio += frame
        val level = sqrt(frame.fold(0.0) { sum, x -> sum + x.toDouble() * x } / frame.size).toFloat()
        val limit = maxOf(MIN_LEVEL, room() * LOUDER)
        if (start < 0) {
            levels += level
            if (levels.size > ROOM) levels.removeAt(0)
            loud = if (level > limit) loud + 1 else 0
            if (loud >= ONSET) {
                start = audio.size - loud * frame.size
                last = audio.size
                problem = null
            } else {
                trim()
            }
            return null
        }
        if (level > limit) {
            last = audio.size
            quiet = 0
        } else {
            quiet++
        }
        // Espera o silêncio até em fala comprida, para o fim dela não passar por um nome.
        val endless = audio.size - start > ENDLESS
        if (quiet * frame.size < AFTER && !endless) return null
        if (endless) levels.clear()
        val size = last - start
        val take = Take(audio, start, last)
        problem = if (size < SHORTEST) Problem.SHORT else if (size > LONGEST) Problem.LONG else null
        audio = ShortArray(0)
        start = -1
        loud = 0
        quiet = 0
        return take.takeIf { problem == null }
    }

    /** Nível do ambiente: o quarto mais silencioso do último segundo e meio. */
    private fun room() = levels.sorted().getOrElse(levels.size / 4) { 0f }

    private fun trim() {
        if (audio.size > BEFORE) audio = audio.copyOfRange(audio.size - BEFORE, audio.size)
    }

    companion object {
        const val FRAME = 320
        private const val ROOM = 75
        private const val ONSET = 3
        private const val LOUDER = 3f
        private const val MIN_LEVEL = 120f
        private const val BEFORE = 28_800
        private const val AFTER = 11_200
        private const val SHORTEST = 3_200
        private const val LONGEST = 25_600
        private const val ENDLESS = 80_000
    }
}

/**
 * Aprende um nome com poucas gravações. Compara a voz da pessoa com horas de fala comum em português,
 * já resumidas em números no arquivo nome.bin, e escolhe o corte pelo que quase confundiu.
 */
class NameSchool(bank: InputStream, private val detector: () -> WakeWordDetector) {
    private val mean: FloatArray
    private val inverse: FloatArray
    private val scale: FloatArray
    private val lengths: IntArray
    private val speech: ByteArray

    init {
        val data = ByteBuffer.wrap(bank.use(InputStream::readBytes)).order(ByteOrder.LITTLE_ENDIAN)
        check(data.getInt() == FRAMES) { "nome.bin de outra versão" }
        val pieces = data.getInt()
        val rows = data.getInt()
        fun floats(size: Int) = FloatArray(size) { data.getFloat() }
        mean = floats(WINDOW)
        inverse = floats(WINDOW * WINDOW)
        scale = floats(SIZE)
        lengths = IntArray(pieces) { data.getInt() }
        speech = ByteArray(rows * SIZE).also(data::get)
    }

    class Lesson(val model: NameModel, /** Quantas gravações as outras não reconheceriam. */ val odd: Int)

    fun learn(takes: List<Take>, random: Random = Random(7)): Lesson {
        val studied = detector().use { ear -> takes.map { study(ear, it, random) } }
        val odd = studied.indices.count { i ->
            val others = studied.filterIndexed { j, _ -> j != i }
            val model = fit(others.flatMap { it.name })
            studied[i].all.maxOf(model::likeness) < model.base
        }
        return Lesson(fit(studied.flatMap { it.name }), odd)
    }

    private class Studied(val name: List<FloatArray>, val all: List<FloatArray>)

    /** Ouve a gravação limpa e com chiado, em volumes diferentes, como o microfone ouviria no dia a dia. */
    private fun study(ear: WakeWordDetector, take: Take, random: Random): Studied {
        val name = mutableListOf<FloatArray>()
        val all = mutableListOf<FloatArray>()
        for ((i, noise) in NOISES.withIndex()) {
            val lead = maxOf(0, LEAD - take.start) + random.nextInt(WakeWordDetector.CHUNK)
            val sound = mix(take, lead, noise, random)
            ear.reset()
            var heard = 0
            while (heard + WakeWordDetector.CHUNK <= sound.size) {
                ear.hear(sound.copyOfRange(heard, heard + WakeWordDetector.CHUNK))
                heard += WakeWordDetector.CHUNK
                if (heard < WakeWordDetector.WARM * WakeWordDetector.CHUNK) continue
                val window = ear.recent(FRAMES)
                if (i == 0) all += window
                if (heard - (lead + take.end) in 0..LATE) name += window
            }
        }
        check(name.isNotEmpty()) { "gravação vazia" }
        return Studied(name, all)
    }

    private fun mix(take: Take, lead: Int, noise: Float?, random: Random): ShortArray {
        val sound = FloatArray(lead + take.audio.size)
        for (i in take.audio.indices) sound[lead + i] = take.audio[i].toFloat()
        if (noise != null) {
            var power = 0.0
            for (i in take.start until take.end) power += sound[lead + i].toDouble() * sound[lead + i]
            var low = 0f
            val hiss = FloatArray(sound.size) {
                val white = random.nextGaussian().toFloat()
                low = low * 0.95f + white * 0.31f
                white + 3f * low
            }
            val own = hiss.fold(0.0) { sum, x -> sum + x * x } / hiss.size
            val gain = sqrt(power / (take.end - take.start) / own).toFloat() * noise
            val volume = 0.4f + random.nextFloat()
            for (i in sound.indices) sound[i] = (sound[i] + hiss[i] * gain) * volume
        }
        return ShortArray(sound.size) { sound[it].coerceIn(-32768f, 32767f).toInt().toShort() }
    }

    /** Análise discriminante: realça o que o nome tem de diferente da fala comum. */
    private fun fit(name: List<FloatArray>): NameModel {
        val gap = FloatArray(WINDOW) { i -> (name.sumOf { it[i].toDouble() } / name.size).toFloat() - mean[i] }
        val weights = FloatArray(WINDOW)
        for (row in 0 until WINDOW) {
            var sum = 0f
            for (i in 0 until WINDOW) sum += inverse[row * WINDOW + i] * gap[i]
            weights[row] = sum
        }
        val size = dot(weights, gap)
        for (i in weights.indices) weights[i] /= size
        val bias = -dot(weights, mean)
        return NameModel(weights, bias, base(weights, bias))
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var sum = 0f
        for (i in a.indices) sum += a[i] * b[i]
        return sum
    }

    /** O segundo trecho de fala comum mais parecido com o nome marca o corte. */
    private fun base(weights: FloatArray, bias: Float): Float {
        val scaled = FloatArray(WINDOW) { weights[it] * scale[it % SIZE] }
        var first = -Float.MAX_VALUE
        var second = first
        var row = 0
        for (length in lengths) {
            var best = -Float.MAX_VALUE
            for (start in row..row + length - FRAMES) {
                var sum = bias
                val at = start * SIZE
                for (i in 0 until WINDOW) sum += scaled[i] * speech[at + i]
                if (sum > best) best = sum
            }
            row += length
            if (best > first) {
                second = first
                first = best
            } else if (best > second) {
                second = best
            }
        }
        return second.coerceAtLeast(LOWEST)
    }

    companion object {
        /** Janela de cinco resumos seguidos, pouco mais de um segundo de som. */
        const val FRAMES = 5
        private const val SIZE = WakeWordDetector.EMBEDDING_SIZE
        const val WINDOW = FRAMES * SIZE
        private const val LEAD = 25_600
        private const val LATE = 4_160
        private const val LOWEST = 0.45f

        /** Chiado em relação à voz: nenhum, 25, 18 e 12 dB abaixo. */
        private val NOISES = listOf(null, 0.056f, 0.126f, 0.251f)
    }
}
