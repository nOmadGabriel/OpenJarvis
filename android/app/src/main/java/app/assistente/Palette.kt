package app.assistente

import kotlin.math.pow

object Palette {
    private val COLORS = listOf(
        "Azul" to 0xFF4CC3FF.toInt(),
        "Violeta" to 0xFFB79BFF.toInt(),
        "Rosa" to 0xFFFF8FB8.toInt(),
        "Âmbar" to 0xFFFFB454.toInt(),
        "Verde" to 0xFF5FE0A8.toInt(),
        "Branco" to 0xFFE8ECF5.toInt(),
    )

    private val DEEP = listOf(
        "Violeta" to 0xFF6B4FD3.toInt(),
        "Azul-petróleo" to 0xFF11756F.toInt(),
        "Coral" to 0xFFC4423C.toInt(),
        "Azul" to 0xFF2A66C4.toInt(),
        "Rosa" to 0xFFB93A80.toInt(),
    )

    /** Cores oferecidas: no tema da coruja, o limão das poções entra no lugar do verde; no claro, tons fechados. */
    fun colors(skin: Skin) = when (skin) {
        Skin.FUTURIST -> COLORS
        Skin.OWL -> COLORS.map { if (it.first == "Verde") "Limão" to skin.defaultColor else it }
        Skin.CLINIC -> DEEP
    }

    private fun luminance(rgb: List<Int>): Double {
        val (r, g, b) = rgb.map { (it / 255.0).let { v -> if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) } }
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** Clareia cores escuras, ou escurece as claras em fundo claro, até o anel e os textos ficarem legíveis. */
    fun readable(color: Int, light: Boolean = false): Int {
        var rgb = listOf(color shr 16 and 255, color shr 8 and 255, color and 255)
        fun glow() = rgb[0] * 0.3 + rgb[1] * 0.59 + rgb[2] * 0.11
        // Contraste de pelo menos 4,5 com branco e com o papel.
        while (light && luminance(rgb) > 0.17) rgb = rgb.map { it * 19 / 20 }
        while (!light && glow() < 150) rgb = rgb.map { minOf(255, it + (255 - it) / 10 + 1) }
        return 255 shl 24 or (rgb[0] shl 16) or (rgb[1] shl 8) or rgb[2]
    }

    fun mix(top: Int, bottom: Int, amount: Float): Int {
        fun channel(shift: Int): Int {
            val from = bottom shr shift and 255
            return (from + ((top shr shift and 255) - from) * amount).toInt() shl shift
        }
        return 255 shl 24 or channel(16) or channel(8) or channel(0)
    }
}
