package app.assistente

import app.assistente.VolumeOrder.Sound.ALARM
import app.assistente.VolumeOrder.Sound.RING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeTest {
    private fun check(order: VolumeOrder, vararg texts: String) =
        texts.forEach { assertEquals(it, Command.Volume(order), CommandParser.parse(it)) }

    @Test
    fun `aumenta e abaixa`() {
        check(VolumeOrder(change = 15), "Aumenta o volume", "aumente o som", "Hey Jarvis, sobe o volume, por favor", "mais alto", "aumentar a música", "aumenta mais o volume")
        check(VolumeOrder(change = -15), "Abaixa o volume", "diminua o som", "fala mais baixo", "abaixa a música", "Pode baixar o volume")
        check(VolumeOrder(change = 7), "aumenta um pouco o volume", "aumenta o volume um pouco", "um pouco mais alto")
        check(VolumeOrder(change = -30), "abaixa bastante o som", "muito mais baixo")
        check(VolumeOrder(change = 20), "aumenta o volume em 20%", "aumente o volume em vinte por cento")
    }

    @Test
    fun `volume exato e mudo`() {
        check(VolumeOrder(level = 50), "Volume em 50%", "coloca o volume em cinquenta por cento", "volume 5", "volume no meio", "deixa o volume na metade", "volume 50")
        check(VolumeOrder(level = 5), "volume em 5%")
        check(VolumeOrder(level = 80), "aumenta o volume para 80%", "coloque o volume no 8")
        check(VolumeOrder(level = 100), "volume no máximo", "aumenta o volume ao máximo", "volume em 100%", "volume cem por cento", "volume 10")
        check(VolumeOrder(level = 10), "volume no mínimo")
        check(VolumeOrder(level = 0), "mudo", "coloca no mudo", "tira o som", "volume zero", "silencia o som", "deixa o celular no mudo")
        check(VolumeOrder(), "qual é o volume?", "como está o volume")
    }

    @Test
    fun `alarme e toque`() {
        check(VolumeOrder(ALARM, level = 100), "volume do alarme no máximo", "coloca o volume do despertador em 100%")
        check(VolumeOrder(ALARM, change = 15), "aumenta o volume do alarme")
        check(VolumeOrder(RING, change = -15), "abaixa o volume do toque")
        check(VolumeOrder(), "qual o volume da música")
    }

    @Test
    fun `nao confunde com outros pedidos`() {
        listOf(
            "qual é o volume de uma esfera", "toca Som de Cristal", "para a música", "coloca o som do Legião Urbana", "alarme às 7", "como aumentar o volume do cabelo",
            "volume 300", "desliga o alarme", "cinema mudo", "toca a música Mais Alto",
        ).forEach { assertTrue("$it: ${CommandParser.parse(it)}", CommandParser.parse(it) !is Command.Volume) }
    }
}
