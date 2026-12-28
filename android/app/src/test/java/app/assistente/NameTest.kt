package app.assistente

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ensina o nome com vozes sintéticas, do microfone até o detector. */
class NameTest {
    private fun asset(name: String) = File(System.getProperty("wakeModels")!!, name).readBytes()

    private fun detector(name: NameModel? = null) =
        WakeWordDetector(asset("melspectrogram.onnx"), asset("embedding_model.onnx"), null, name)

    private fun sound(name: String): ShortArray {
        val file = File(javaClass.getResource("/nome/$name.wav")!!.toURI())
        val pcm = ByteBuffer.wrap(file.readBytes(), 44, file.length().toInt() - 44).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(pcm.remaining()).also { pcm.get(it) }
    }

    private val random = Random(1)

    private fun room(seconds: Double) = ShortArray((seconds * 16_000).toInt()) { (random.nextGaussian() * 30).toInt().toShort() }

    private fun cut(audio: ShortArray, cutter: TakeCutter = TakeCutter()) =
        (0..audio.size - TakeCutter.FRAME step TakeCutter.FRAME).mapNotNull { cutter.feed(audio.copyOfRange(it, it + TakeCutter.FRAME)) }

    private fun best(detector: WakeWordDetector, audio: ShortArray): Float {
        detector.reset()
        return (0..audio.size - WakeWordDetector.CHUNK step WakeWordDetector.CHUNK)
            .maxOf { detector.process(audio.copyOfRange(it, it + WakeWordDetector.CHUNK)) }
    }

    @Test
    fun `aprende o nome e ignora o resto`() {
        val lesson = (0 until 5).fold(room(1.0)) { all, i -> all + sound("aula$i") + room(1.5) }
        val takes = cut(lesson)
        assertEquals(5, takes.size)
        val learned = NameSchool(File("src/main/assets/nome.bin").inputStream(), ::detector).learn(takes)
        assertEquals(0, learned.odd)

        val file = File.createTempFile("chamado", ".bin")
        learned.model.save(file)
        val model = NameModel.load(file)!!
        assertArrayEquals(learned.model.weights, model.weights, 0f)
        assertEquals(learned.model.base, model.base, 0f)
        file.writeBytes(byteArrayOf(0, 0, 0, 9))
        assertNull(NameModel.load(file))
        file.delete()

        detector(model).use {
            val called = best(it, room(2.0) + sound("chama") + room(1.0))
            val chat = best(it, room(2.0) + sound("conversa") + room(1.0))
            println("chamado $called, conversa $chat, corte ${model.base}")
            assertTrue("chamado $called", called > 0.5f)
            assertTrue("conversa $chat", chat < 0.35f)
            assertTrue(best(it, room(3.0)) < 0.35f)
        }
    }

    @Test
    fun `recusa estalo e frase comprida`() {
        val cutter = TakeCutter()
        assertTrue(cut(room(1.0) + ShortArray(1_600) { 8_000 } + room(1.5), cutter).isEmpty())
        assertEquals(TakeCutter.Problem.SHORT, cutter.problem)
        assertTrue(cut(ShortArray(60_000) { if (it % 40 < 20) 6_000 else -6_000 } + room(1.0), cutter).isEmpty())
        assertEquals(TakeCutter.Problem.LONG, cutter.problem)
        val good = cut(room(1.5) + sound("aula1") + room(1.5), cutter).single()
        assertTrue(good.end - good.start in 3_200..25_600 && good.start > 0 && good.end <= good.audio.size)
        assertNull(cutter.problem)
    }
}
