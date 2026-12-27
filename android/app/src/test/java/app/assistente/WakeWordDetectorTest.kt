package app.assistente

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertTrue
import org.junit.Test

/** Usa os modelos reais. Os áudios são vozes sintéticas em WAV PCM de 16 bits, 16 kHz, mono. */
class WakeWordDetectorTest {
    private val models = File(System.getProperty("wakeModels")!!)

    private fun scores(folder: String): Map<String, Float> {
        val files = File(javaClass.getResource("/$folder")!!.toURI()).listFiles()!!.sorted()
        assertTrue("sem áudios em $folder", files.isNotEmpty())
        val (mel, embedding, wake) = listOf("melspectrogram", "embedding_model", "hey_jarvis_v0.1")
            .map { File(models, "$it.onnx").readBytes() }
        return WakeWordDetector(mel, embedding, wake).use { detector ->
            files.associate { file ->
                detector.reset()
                file.name to best(detector, samples(file))
            }
        }
    }

    private fun samples(file: File): ShortArray {
        val pcm = ByteBuffer.wrap(file.readBytes(), WAV_HEADER, file.length().toInt() - WAV_HEADER)
            .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(pcm.remaining()).also { pcm.get(it) }
    }

    private fun best(detector: WakeWordDetector, audio: ShortArray): Float {
        var best = 0f
        for (start in 0..audio.size - WakeWordDetector.CHUNK step WakeWordDetector.CHUNK) {
            best = maxOf(best, detector.process(audio.copyOfRange(start, start + WakeWordDetector.CHUNK)))
        }
        return best
    }

    @Test
    fun `ativa com hey jarvis`() {
        val scores = scores("desperta")
        println(scores)
        assertTrue(scores.toString(), scores.values.all { it > 0.9f })
    }

    @Test
    fun `nao ativa com conversa comum`() {
        val scores = scores("ignora")
        println(scores)
        assertTrue(scores.toString(), scores.values.all { it < 0.1f })
    }

    private companion object {
        const val WAV_HEADER = 44
    }
}
