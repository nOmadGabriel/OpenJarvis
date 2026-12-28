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
    /** Barra das telas e o que se escreve sobre a cor escolhida. */
    val bar: Int, val onAccent: Int,
    /** Fundo claro: a cor escolhida é escurecida em vez de clareada. */
    val light: Boolean = false,
    /** Arquivo com os desenhos do personagem; nulo mostra só o anel. */
    val drawings: String? = null,
    val words: Words = Words(),
) {
    FUTURIST(
        "Futurista", 0xFF13141B.toInt(), 0xFF20222D.toInt(), 0xFF2F3240.toInt(), 0xFFF3F1F6.toInt(), 0xFFB9B6C6.toInt(),
        paper = 0xFF20222D.toInt(), ink = 0xFFF3F1F6.toInt(), inkSoft = 0xFFB9B6C6.toInt(), inkAccent = null,
        defaultColor = 0xFF4CC3FF.toInt(), font = "nunito.ttf", titleFont = null,
        bar = 0xFF20222D.toInt(), onAccent = 0xFF13141B.toInt(),
    ),
    OWL(
        "Coruja no galho", 0xFF0B1510.toInt(), 0xFF1D3126.toInt(), 0xFF3C6047.toInt(), 0xFFF4F8E8.toInt(), 0xFFDBE6CC.toInt(),
        paper = 0xFFE6E8CD.toInt(), ink = 0xFF1E2A1C.toInt(), inkSoft = 0xFF46523F.toInt(), inkAccent = 0xFF4B2F5E.toInt(),
        defaultColor = 0xFFC3EC74.toInt(), font = "alegreya.ttf", titleFont = "macondo.ttf",
        bar = 0xFF0B1510.toInt(), onAccent = 0xFF0B1510.toInt(), drawings = "coruja.txt",
        words = Words(
            waiting = "Pode chamar", listening = "A coruja está atenta", searching = "Folheando os livros",
            writing = "Anotando na agenda", touch = "aqui", stop = "na coruja", color = "Cor da magia",
        ),
    ),
    CLINIC(
        "Consultório", 0xFFECDCC3.toInt(), 0xFFFFFAF4.toInt(), 0xFFE6DCF7.toInt(), 0xFF2B2440.toInt(), 0xFF3B3150.toInt(),
        paper = 0xFFFFFAF4.toInt(), ink = 0xFF2B2440.toInt(), inkSoft = 0xFF3B3150.toInt(), inkAccent = null,
        defaultColor = 0xFF6B4FD3.toInt(), font = "nunito.ttf", titleFont = "grandstander.ttf",
        bar = 0xFFFFFAF4.toInt(), onAccent = 0xFFFFFFFF.toInt(), light = true, drawings = "consultorio.txt",
        words = Words(
            waiting = "Pode chamar", listening = "O cérebro está atento", searching = "Consultando os livros",
            writing = "Anotando na agenda", touch = "aqui", stop = "no cérebro",
        ),
    );

    /** Tem personagem e cenário. */
    val scenic get() = drawings != null

    /** O que a tela inicial diz em cada momento. */
    class Words(
        val waiting: String = "Pode falar", val listening: String = "", val searching: String = "Pesquisando",
        val writing: String = "Respondendo", val touch: String = "no anel", val stop: String = "no anel",
        val color: String = "Cor do anel",
    )
}
