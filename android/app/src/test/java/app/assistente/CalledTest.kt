package app.assistente

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalledTest {
    @Test
    fun `tira o nome de quem chama`() {
        mapOf(
            "Drácula" to "", "drácula, Drácula!" to "", "Oi Drácula" to "", "Hey Jarvis" to "",
            "Drácula, que horas são?" to "que horas são?", "ei Drácula toque Legião" to "toque Legião", "Drácula sim" to "sim",
            "que horas são, Drácula" to "que horas são",
        ).forEach { (said, left) -> assertEquals(said, left, Called.strip(said, "Drácula")) }
        assertEquals("abra a agenda", Called.strip("Zé Maria, abra a agenda", "Zé Maria"))
    }

    @Test
    fun `o nome como assunto fica`() {
        listOf("Drácula de Bram Stoker", "me fale sobre Drácula", "quem foi Drácula", "oi", "e amanhã", "claro", "", "Dráculas")
            .forEach { assertEquals(it, it, Called.strip(it, "Drácula")) }
        assertEquals("claro", Called.strip("claro", "Clara"))
    }

    @Test
    fun `o toque nao estala nem estoura`() {
        val sound = Cues.chime(listOf(660.0, 988.0), 75, 0.8)
        assertEquals(6614, sound.size)
        assertEquals(0, sound.first().toInt())
        assertTrue(kotlin.math.abs(sound.last().toInt()) < 100)
        assertTrue(sound.maxOf { kotlin.math.abs(it.toInt()) } in 18_000..27_000)
    }

    @Test
    fun `a faixa mostra o fim de uma frase longa`() {
        assertEquals("que horas são", StripView.tail("que horas são"))
        val long = StripView.tail("me explique sobre vulcões e por que alguns deles soltam muita cinza bem devagar")
        assertTrue(long, long.startsWith("…") && long.endsWith("cinza bem devagar") && long.length <= 49)
    }
}
