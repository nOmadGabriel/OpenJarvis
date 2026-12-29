package app.assistente

/** Vozes do app, na ordem em que aparecem em Ajustes. [number] é o lugar no modelo Supertonic; [file], o nome no Phonon. */
enum class Voice(val label: String, val pack: VoicePack, val number: Int = 0, val file: String? = null) {
    CLARICE("Clarice", VoicePack.BRAZIL, file = "clarice"), OTAVIO("Otávio", VoicePack.BRAZIL, file = "otavio"),
    VITOR("Vitor", VoicePack.BRAZIL, file = "vitor"),
    F5("Feminina 5", VoicePack.WORLD, 4), M5("Masculina 5", VoicePack.WORLD, 9),
    F1("Feminina 1", VoicePack.WORLD, 0), M1("Masculina 1", VoicePack.WORLD, 5),
    F2("Feminina 2", VoicePack.WORLD, 1), M2("Masculina 2", VoicePack.WORLD, 6),
    F3("Feminina 3", VoicePack.WORLD, 2), M3("Masculina 3", VoicePack.WORLD, 7),
    F4("Feminina 4", VoicePack.WORLD, 3), M4("Masculina 4", VoicePack.WORLD, 8);

    val rate get() = if (pack == VoicePack.BRAZIL) Phonon.RATE else Supertonic.RATE

    companion object {
        /** A voz escolhida ou, se o pacote dela não está no celular, a primeira que estiver. Nulo quando não há nenhuma. */
        fun pick(chosen: String?, installed: (VoicePack) -> Boolean): Voice? =
            entries.find { it.name == chosen && installed(it.pack) } ?: listOf(F5, CLARICE).find { installed(it.pack) }
    }
}
