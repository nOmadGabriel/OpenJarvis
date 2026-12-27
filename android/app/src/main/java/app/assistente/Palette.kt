package app.assistente

object Palette {
    private val COLORS = listOf(
        "Azul" to 0xFF4CC3FF.toInt(),
        "Violeta" to 0xFFB79BFF.toInt(),
        "Rosa" to 0xFFFF8FB8.toInt(),
        "Âmbar" to 0xFFFFB454.toInt(),
        "Verde" to 0xFF5FE0A8.toInt(),
        "Branco" to 0xFFE8ECF5.toInt(),
    )

    /** Cores oferecidas: no tema da coruja, o limão das poções entra no lugar do verde. */
    fun colors(skin: Skin) =
        if (skin == Skin.OWL) COLORS.map { if (it.first == "Verde") "Limão" to skin.defaultColor else it } else COLORS

    /** Clareia cores escuras até o anel e os textos ficarem legíveis sobre o fundo. */
    fun readable(color: Int): Int {
        var rgb = listOf(color shr 16 and 255, color shr 8 and 255, color and 255)
        while (rgb[0] * 0.3 + rgb[1] * 0.59 + rgb[2] * 0.11 < 150) {
            rgb = rgb.map { minOf(255, it + (255 - it) / 10 + 1) }
        }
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
