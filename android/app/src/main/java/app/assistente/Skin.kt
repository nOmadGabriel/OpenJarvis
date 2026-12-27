package app.assistente

/** Aparência do app. Cada pessoa escolhe a sua em Ajustes. */
enum class Skin(
    val label: String,
    val background: Int, val card: Int, val raised: Int, val text: Int, val soft: Int,
    /** Cartão da conversa, da agenda e do histórico, com as cores do que se escreve nele. */
    val paper: Int, val ink: Int, val inkSoft: Int,
    /** Destaque sobre o papel; nulo usa a cor escolhida. */
    val inkAccent: Int?,
    val defaultColor: Int, val font: String, val titleFont: String?,
) {
    FUTURIST(
        "Futurista", 0xFF13141B.toInt(), 0xFF20222D.toInt(), 0xFF2F3240.toInt(), 0xFFF3F1F6.toInt(), 0xFFB9B6C6.toInt(),
        paper = 0xFF20222D.toInt(), ink = 0xFFF3F1F6.toInt(), inkSoft = 0xFFB9B6C6.toInt(), inkAccent = null,
        defaultColor = 0xFF4CC3FF.toInt(), font = "nunito.ttf", titleFont = null,
    ),
    OWL(
        "Coruja no galho", 0xFF0B1510.toInt(), 0xFF1D3126.toInt(), 0xFF3C6047.toInt(), 0xFFF4F8E8.toInt(), 0xFFDBE6CC.toInt(),
        paper = 0xFFE6E8CD.toInt(), ink = 0xFF1E2A1C.toInt(), inkSoft = 0xFF46523F.toInt(), inkAccent = 0xFF4B2F5E.toInt(),
        defaultColor = 0xFFC3EC74.toInt(), font = "alegreya.ttf", titleFont = "macondo.ttf",
    ),
}
