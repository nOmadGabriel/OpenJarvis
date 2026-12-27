package app.assistente

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteTest {
    private fun light(c: Int) = (c shr 16 and 255) * 0.3 + (c shr 8 and 255) * 0.59 + (c and 255) * 0.11

    @Test
    fun `cores da lista ficam iguais e as escuras sao clareadas`() {
        Skin.entries.flatMap(Palette::colors).forEach { (name, color) -> assertEquals(name, color, Palette.readable(color)) }
        listOf(0xFF000000, 0xFF0000FF, 0xFF7A0000).forEach { assertTrue(light(Palette.readable(it.toInt())) >= 150) }
    }
}
