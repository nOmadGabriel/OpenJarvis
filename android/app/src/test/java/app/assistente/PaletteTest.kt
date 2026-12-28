package app.assistente

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PaletteTest {
    private fun light(c: Int) = (c shr 16 and 255) * 0.3 + (c shr 8 and 255) * 0.59 + (c and 255) * 0.11

    @Test
    fun `cores da lista ficam iguais e as escuras sao clareadas`() {
        Skin.entries.forEach { skin ->
            Palette.colors(skin).forEach { (name, color) -> assertEquals(name, color, Palette.readable(color, skin.light)) }
            assertTrue(skin.label, Palette.colors(skin).any { it.second == skin.defaultColor })
        }
        listOf(0xFF000000, 0xFF0000FF, 0xFF7A0000).forEach { assertTrue(light(Palette.readable(it.toInt())) >= 150) }
    }

    private fun luminance(color: Int): Double {
        val (r, g, b) = listOf(16, 8, 0).map {
            val part = (color shr it and 255) / 255.0
            if (part <= 0.03928) part / 12.92 else Math.pow((part + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    private fun contrast(a: Int, b: Int): Double {
        val (low, high) = listOf(luminance(a), luminance(b)).sorted()
        return (high + 0.05) / (low + 0.05)
    }

    @Test
    fun `textos ficam legiveis em todas as aparencias`() {
        Skin.entries.forEach { skin ->
            Palette.colors(skin).forEach { (name, color) ->
                assertTrue("${skin.label}, $name", contrast(color, skin.onAccent) >= 4.5)
                assertTrue("${skin.label}, $name no papel", contrast(skin.inkAccent ?: color, skin.paper) >= 4.5)
            }
            for (back in listOf(skin.background, skin.card, skin.raised, skin.bar)) {
                assertTrue(skin.label, contrast(skin.text, back) >= 4.5)
            }
            for (back in listOf(skin.background, skin.card)) assertTrue(skin.label, contrast(skin.soft, back) >= 4.5)
            assertTrue(skin.label, contrast(skin.ink, skin.paper) >= 4.5 && contrast(skin.inkSoft, skin.paper) >= 4.5)
        }
    }

    @Test
    fun `cores claras sao escurecidas no fundo claro`() {
        for (hue in listOf(0xFFFFFF59, 0xFF59FFFF, 0xFFFFFFFF)) {
            assertTrue(contrast(Palette.readable(hue.toInt(), light = true), 0xFFFFFFFF.toInt()) >= 4.5)
        }
    }
}
